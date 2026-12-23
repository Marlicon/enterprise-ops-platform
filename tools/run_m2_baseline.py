"""M2 正式基线：sentinelops_data_v2 上、无结果缓存/无额外优化的读路径基线。

做法（固定环境、固定数据、固定档位）：
- 4 个业务负载场景：KPI 卡片 / 30 天趋势 / 区域热力 / 条件维度查询；
- 每个场景先做「冷」测量：重启 app（清空内存 EXPLAIN 缓存）+ FLUSHDB（清空 Redis
  指标口径缓存/会话/限流计数）→ 登录 → 单次首查记 coldFirstLatencyMs；
- 再做「热」负载：预热 5 次后，以并发 10 发 200 个请求，记吞吐 / p50 / p95 / p99 /
  成功率；用 Actuator 计数差值记「数据库 SQL 次数」（query.stage.execute）、
  EXPLAIN 次数、缓存命中、舱壁拒绝、审计写入等；
- 结果落 `Plan/evidence/m2_baseline_*.json`。

说明：M2 时点**还没有结果缓存**（M4 才做）；「缓存命中」只来自既有的指标口径
Redis 缓存与 EXPLAIN 内存缓存。唯一 requestId 保证不命中幂等快照。
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import platform
import statistics
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

PROJECT_ONE = Path(__file__).resolve().parents[1]

SCENARIOS = {
    "kpi_card": {
        "title": "KPI 卡片：全窗口订单总量（单行聚合）",
        "metric": "sales_order_count",
        "groupBy": [],
        "filters": [],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"},
        "limit": 100,
        "expectRows": 1,
    },
    "trend_30d": {
        "title": "30 天趋势：2026-09 每日订单量",
        "metric": "sales_order_count",
        "groupBy": ["stat_date"],
        "filters": [],
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"},
        "limit": 100,
        # v2 快照在 2026-09 仅 12 个有订单的日期（v1 为 24）。
        "expectRows": 12,
    },
    "region_heatmap": {
        "title": "区域热力：2026-09 区域×行业工单量",
        "metric": "ticket_count",
        "groupBy": ["region", "industry"],
        "filters": [],
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"},
        "limit": 100,
        # v2：6 个大区 × 6 个行业（v1 为 33 个有量组合）。
        "expectRows": 36,
    },
    "filtered_dimension": {
        "title": "条件维度查询：华东·制造 各产品订单量（全窗口）",
        "metric": "sales_order_count",
        "groupBy": ["product"],
        "filters": [
            {"field": "region", "op": "EQ", "value": "华东"},
            {"field": "industry", "op": "EQ", "value": "制造"},
        ],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"},
        "limit": 100,
        "expectRows": 8,
    },
}

# Actuator 计数（Timer 的 COUNT 与 Counter 同为单调累计）：前后差值即本次窗口发生次数。
METRICS = [
    ("query.stage.execute", "sqlExecute"),
    ("query.stage.cost_gate", "costGateChecks"),
    ("query.stage.audit_write", "auditWrites"),
    ("query.stage.metric_resolve", "metricResolve"),
    ("query.cost.gate.allow", "costGateAllow"),
    ("query.cost.gate.reject", "costGateReject"),
    ("query.cost.explain.cache.hit", "explainCacheHit"),
    ("metric.cache.hit", "metricCacheHit"),
    ("metric.cache.miss", "metricCacheMiss"),
    ("metric.cache.degrade", "metricCacheDegrade"),
    ("query.isolation.rejected", "isolationRejected"),
    ("query.isolation.cancelled", "isolationCancelled"),
    ("audit.lost", "auditLost"),
]

COUNTER_KEYS = [key for _, key in METRICS]


def http_json(method: str, url: str, payload: dict | None = None,
              token: str | None = None, request_id: str | None = None,
              timeout: float = 30) -> tuple[int, dict]:
    headers = {}
    data = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload).encode("utf-8")
    if token:
        headers["Authorization"] = token
    if request_id:
        headers["X-Request-Id"] = request_id
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            return resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            return exc.code, (json.loads(raw) if raw else {})
        except ValueError:
            return exc.code, {"raw": raw[:200].decode("utf-8", "replace")}


def login(base: str, username: str, password: str) -> str:
    status, body = http_json("POST", f"{base}/api/v1/auth/login",
                             {"username": username, "password": password})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed for {username}: http={status} body={body}")
    return body["data"]["token"]


def payload_for(scenario: str, request_id: str) -> dict:
    spec = SCENARIOS[scenario]
    return {
        "requestId": request_id,
        "metricId": spec["metric"],
        "groupBy": spec["groupBy"],
        "filters": spec["filters"],
        "timeRange": spec["timeRange"],
        "limit": spec["limit"],
    }


def query_once(base: str, token: str, scenario: str, request_id: str,
               timeout: float = 30) -> tuple[float, bool, int]:
    payload = payload_for(scenario, request_id)
    started = time.perf_counter()
    status, body = http_json("POST", f"{base}/api/v1/queries", payload, token,
                             request_id=request_id, timeout=timeout)
    elapsed_ms = (time.perf_counter() - started) * 1000
    rows = ((body.get("data") or {}).get("rows") or []) if isinstance(body.get("data"), dict) else []
    ok = status == 200 and body.get("code") == 0 and len(rows) == SCENARIOS[scenario]["expectRows"]
    return elapsed_ms, ok, (body.get("code") if not ok else 0)


def read_actuator_counters(base: str) -> dict[str, float]:
    result = {}
    for name, key in METRICS:
        try:
            with urllib.request.urlopen(f"{base}/actuator/metrics/{name}", timeout=3) as resp:
                body = json.loads(resp.read().decode("utf-8"))
            value = next((m.get("value") for m in body.get("measurements", [])
                          if m.get("statistic") == "COUNT"), None)
            if value is not None:
                result[key] = float(value)
        except Exception:
            pass
    return result


def diff_counters(before: dict[str, float], after: dict[str, float]) -> dict[str, float]:
    out = {}
    for _, key in METRICS:
        if key in before and key in after:
            out[key + "Delta"] = round(after[key] - before[key], 3)
    return out


def percentile(values: list[float], ratio: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    index = min(len(ordered) - 1, int(len(ordered) * ratio))
    return round(ordered[index], 2)


def run_load(base: str, token: str, scenario: str, concurrency: int, requests: int,
             timeout: float, run_id: str) -> dict:
    def task(sequence: int):
        rid = f"m2-{scenario}-{run_id}-{sequence}"
        return query_once(base, token, scenario, rid, timeout)

    started = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        outcomes = list(pool.map(task, range(requests)))
    elapsed = time.perf_counter() - started

    latencies = [o[0] for o in outcomes]
    successes = sum(1 for o in outcomes if o[1])
    errors: dict[str, int] = {}
    for _, ok, code in outcomes:
        if not ok:
            errors[str(code)] = errors.get(str(code), 0) + 1
    return {
        "concurrency": concurrency,
        "requests": requests,
        "successes": successes,
        "errors": requests - successes,
        "errorRate": round((requests - successes) / requests, 4),
        "errorCodes": errors,
        "throughputPerSecond": round(requests / elapsed, 2) if elapsed else 0,
        "elapsedSeconds": round(elapsed, 3),
        "p50Ms": round(statistics.median(latencies), 2),
        "p95Ms": percentile(latencies, 0.95),
        "p99Ms": percentile(latencies, 0.99),
        "maxMs": round(max(latencies), 2),
    }


def docker(*args: str, timeout: int = 120) -> subprocess.CompletedProcess:
    return subprocess.run(["docker", *args], capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=timeout)


def wait_health(base: str, timeout_seconds: float = 120) -> float:
    started = time.perf_counter()
    while time.perf_counter() - started < timeout_seconds:
        try:
            with urllib.request.urlopen(f"{base}/actuator/health", timeout=2) as resp:
                if resp.status == 200:
                    return round(time.perf_counter() - started, 2)
        except Exception:
            pass
        time.sleep(0.5)
    raise SystemExit("app did not become healthy")


def read_mysql_int(mysql_container: str, root_password: str, sql: str) -> int | None:
    proc = docker("exec", "-e", f"MYSQL_PWD={root_password}", mysql_container,
                  "mysql", "-uroot", "-N", "-e", sql, timeout=20)
    if proc.returncode != 0:
        return None
    try:
        return int(proc.stdout.strip().splitlines()[0])
    except (ValueError, IndexError):
        return None


def read_mysql_status(mysql_container: str, root_password: str, variable: str) -> int | None:
    """SHOW GLOBAL STATUS LIKE 'X' 的 -N 输出形如 `X\\t123`，取最后一列。"""
    proc = docker("exec", "-e", f"MYSQL_PWD={root_password}", mysql_container,
                  "mysql", "-uroot", "-N", "-e",
                  f"SHOW GLOBAL STATUS LIKE '{variable}'", timeout=20)
    if proc.returncode != 0:
        return None
    lines = proc.stdout.strip().splitlines()
    if not lines:
        return None
    try:
        return int(lines[0].split()[-1])
    except (ValueError, IndexError):
        return None


def cold_prepare(args) -> float:
    """重启 app（清内存 EXPLAIN 缓存）+ FLUSHDB（清 Redis 口径缓存/会话/限流）→ 等健康。"""
    proc = docker("restart", args.app_container)
    if proc.returncode != 0:
        raise SystemExit(f"docker restart failed: {proc.stderr}")
    up_seconds = wait_health(args.url)
    proc = docker("exec", args.redis_container, "redis-cli", "FLUSHDB")
    if proc.returncode != 0:
        raise SystemExit(f"redis FLUSHDB failed: {proc.stderr}")
    return up_seconds


def main() -> int:
    parser = argparse.ArgumentParser(description="M2 v2 baseline benchmark (cold first-query + warm load).")
    parser.add_argument("--url", default="http://127.0.0.1:8080")
    parser.add_argument("--username", default="demo_ops_admin")
    parser.add_argument("--password", default="demo-only")
    parser.add_argument("--concurrency", type=int, default=10)
    parser.add_argument("--requests", type=int, default=200)
    parser.add_argument("--warmup", type=int, default=5)
    parser.add_argument("--timeout", type=float, default=30)
    parser.add_argument("--app-container", default="enterprise-ops-platform-app-1")
    parser.add_argument("--redis-container", default="enterprise-ops-platform-redis-1")
    parser.add_argument("--mysql-container", default="enterprise-ops-platform-mysql-1")
    parser.add_argument("--root-password", default="change-me-root")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--scenarios", default=",".join(SCENARIOS))
    args = parser.parse_args()
    args.url = args.url.rstrip("/")
    scenarios = [s.strip() for s in args.scenarios.split(",") if s.strip()]
    unknown = [s for s in scenarios if s not in SCENARIOS]
    if unknown:
        raise SystemExit(f"unknown scenarios: {unknown}")

    run_id = uuid.uuid4().hex[:8]
    report: dict = {
        "name": "sentinelops_data_v2_M2_baseline",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "runId": run_id,
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"], cwd=PROJECT_ONE,
                                    capture_output=True, text=True).stdout.strip(),
        "method": {
            "cold": "docker restart app（清 EXPLAIN 内存缓存）→ /actuator/health=UP → redis FLUSHDB → 登录 → 单次首查",
            "warm": f"冷首查后预热 {args.warmup} 次 → 并发 {args.concurrency} × {args.requests} 请求（每请求唯一 requestId）",
            "resultCache": "本次压测显式 QUERY_RESULT_CACHE_ENABLED=false（与 M4 cache-off 对照同口径）",
            "sqlCount": "Actuator query.stage.execute COUNT 增量 = 业务 SELECT 执行次数；EXPLAIN 次数 = cost_gate 增量 − explainCacheHit 增量",
        },
        "config": {
            "QUERY_MAX_REQUESTS_PER_MINUTE": "100000",
            "DB_POOL_MAX_SIZE": "50",
            "QUERY_POOL_SIZE": "32",
            "QUERY_MAX_CONCURRENT": "24",
            "QUERY_QUEUE_CAPACITY": "64",
            "QUERY_QUEUE_TIMEOUT_MS": "3000",
            # v2 指标日行为 v1 的 6.4 倍；压测 env 需同步提高扫描/成本上限（见 Plan/15）。
            "QUERY_MAX_SCAN_ROWS": "500000",
            "QUERY_MAX_QUERY_COST": "200000",
            "QUERY_EXECUTION_TIMEOUT_SECONDS": "5",
            "QUERY_RESULT_CACHE_ENABLED": "false",
        },
        "scenarios": {},
    }
    report["host"] = {
        "node": platform.node(),
        "platform": platform.platform(),
        "python": sys.version.split()[0],
        "cpuCount": os.cpu_count(),
        "dockerServer": docker("version", "--format", "{{.Server.Version}}").stdout.strip(),
    }
    try:
        inspect = docker("inspect", args.app_container, "--format",
                         "{{.Image}}|{{.Config.Image}}|{{range .Config.Env}}{{println .}}{{end}}")
        report["appContainerInspect"] = inspect.stdout.strip()[:4000]
    except Exception:
        pass

    for scenario in scenarios:
        print(f"\n=== {scenario} · {SCENARIOS[scenario]['title']} ===", flush=True)
        up_seconds = cold_prepare(args)
        token = login(args.url, args.username, args.password)

        # --- 冷：刚重启 + Redis 清空后的首查 ---
        cold_ms, cold_ok, cold_code = query_once(
            args.url, token, scenario, f"m2-{scenario}-{run_id}-cold")
        print(f"[cold] first query latency={cold_ms:.1f}ms ok={cold_ok} (appUp={up_seconds}s)", flush=True)

        # --- 预热，让指标口径缓存 / EXPLAIN 缓存进入热态 ---
        for i in range(args.warmup):
            query_once(args.url, token, scenario, f"m2-{scenario}-{run_id}-warmup-{i}")

        # --- 热：并发负载 ---
        audit_before = read_mysql_int(args.mysql_container, args.root_password,
                                      "SELECT COUNT(*) FROM gateway_db.query_audit")
        questions_before = read_mysql_status(args.mysql_container, args.root_password, "Questions") or 0
        slow_before = read_mysql_status(args.mysql_container, args.root_password, "Slow_queries") or 0
        counters_before = read_actuator_counters(args.url)
        load = run_load(args.url, token, scenario, args.concurrency, args.requests,
                        args.timeout, run_id)
        counters_after = read_actuator_counters(args.url)
        audit_after = read_mysql_int(args.mysql_container, args.root_password,
                                     "SELECT COUNT(*) FROM gateway_db.query_audit")
        questions_after = read_mysql_status(args.mysql_container, args.root_password, "Questions") or 0
        slow_after = read_mysql_status(args.mysql_container, args.root_password, "Slow_queries") or 0

        deltas = diff_counters(counters_before, counters_after)
        explain_miss = (deltas.get("costGateChecksDelta", 0)
                        - deltas.get("explainCacheHitDelta", 0))
        summary = {
            "title": SCENARIOS[scenario]["title"],
            "payload": payload_for(scenario, "<unique per request>"),
            "expectedRows": SCENARIOS[scenario]["expectRows"],
            "cold": {
                "firstLatencyMs": round(cold_ms, 2),
                "ok": cold_ok,
                "errorCode": None if cold_ok else cold_code,
                "appRestartToHealthySeconds": up_seconds,
            },
            "warmLoad": load,
            "metricsDelta": {
                **deltas,
                "sqlExecutePerRequest": round(deltas.get("sqlExecuteDelta", 0) / args.requests, 4),
                "explainSqlExecutions": round(explain_miss, 2),
                "auditRowsDelta": (audit_after - audit_before)
                if audit_after is not None and audit_before is not None else None,
                "mysqlQuestionsDelta": questions_after - questions_before,
                "mysqlSlowQueriesDelta": slow_after - slow_before,
            },
        }
        report["scenarios"][scenario] = summary
        print(json.dumps({"scenario": scenario, "cold": summary["cold"],
                          "warmLoad": load, "metricsDelta": summary["metricsDelta"]},
                         ensure_ascii=False, indent=2), flush=True)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\nwritten: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
