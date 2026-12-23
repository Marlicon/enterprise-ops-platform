"""M5 过载与隔离验收：查询池/队列/舱壁、缓存命中快速路径、SQL 超时。

场景（v2 隔离度收紧的测试 env：查询池 2 / 舱壁 12 / 队列 8 / 排队超时 1000ms；
成本闸门临时放宽到 rows 1200000 / cost 1000000，让 v2 全窗口 backlog 重查询（~2.2s）真实占住查询线程；
v1 的 rows 200000 / cost 50000 在 v2 上会被成本闸门直接拒绝，不能复现过载）：

1. 预热 KPI 结果缓存（命中快速路径）。
2. 同时发 30 个**不同 limit** 的重查询（ticket_backlog_count 全窗口，~1s/条，cache miss）→
   期望：2 个进入执行、8 个排队、其余 bulkhead/队列满快速拒绝；无 500；排队超时 10008。
3. 过载窗口内探测：登录、GET /api/v1/metrics、指标管理视图、5 个缓存命中查询 →
   期望全部成功且低延迟；`query.isolation.admitted` 不因这 5 个缓存命中增加（不进舱壁/线程池）。
   2026-12-22 成本准入后，探针改用缓存可达的条件维度查询（query_cost≈8627）；KPI/日趋势走 bypass，不能再用作命中探针。
4. 过载后恢复：普通未命中查询正常成功；再做 5 个缓存命中，`query.stage.execute` Δ0 / hit Δ5。
5. SQL 执行超时：`QUERY_EXECUTION_TIMEOUT_SECONDS=1` 下重查询 → QUERY_TIMEOUT(10008) 且
   `query.execution.timeout` 计数 +1。

用法：python -X utf8 tools/m5_overload_check.py --output Plan/evidence/m5_overload_20261218.json
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import statistics
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

PROJECT_ONE = Path(__file__).resolve().parents[1]
BASE = "http://127.0.0.1:8080"

COUNTERS = [
    ("query.isolation.admitted", "admitted"),
    ("query.isolation.rejected", "rejected"),
    ("query.isolation.cancelled", "cancelled"),
    ("query.execution.timeout", "executionTimeout"),
    ("query.result_cache.hit", "cacheHit"),
    ("query.result_cache.miss", "cacheMiss"),
    ("query.result_cache.load", "cacheLoad"),
    ("query.stage.execute", "sqlExecute"),
    ("query.stage.cost_gate", "costGate"),
]

OVERLOAD_ENV = {
    "QUERY_POOL_SIZE": "2",
    "QUERY_MAX_CONCURRENT": "12",
    "QUERY_QUEUE_CAPACITY": "8",
    "QUERY_QUEUE_TIMEOUT_MS": "1000",
    # v2 全窗口 backlog 估算 rows=900,733 / cost 随数据量放大；需高于二者才能进入执行池。
    "QUERY_MAX_QUERY_COST": "1000000",
    "QUERY_MAX_SCAN_ROWS": "1200000",
    "QUERY_MAX_REQUESTS_PER_MINUTE": "100000",
}


def http_json(method: str, path: str, payload: dict | None = None, token: str | None = None,
              headers: dict | None = None, timeout: float = 30) -> tuple[float, int, dict]:
    h = dict(headers or {})
    data = None
    if payload is not None:
        h["Content-Type"] = "application/json"
        data = json.dumps(payload).encode("utf-8")
    if token:
        h["Authorization"] = token
    started = time.perf_counter()
    req = urllib.request.Request(BASE + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            return (time.perf_counter() - started) * 1000, resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            body = json.loads(raw) if raw else {}
        except ValueError:
            body = {}
        return (time.perf_counter() - started) * 1000, exc.code, body


def login(username: str = "demo_ops_admin") -> str:
    _, status, body = http_json("POST", "/api/v1/auth/login", {"username": username, "password": "demo-only"})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed: {body}")
    return body["data"]["token"]


def read_counters() -> dict[str, float]:
    out = {}
    for name, key in COUNTERS:
        try:
            with urllib.request.urlopen(BASE + f"/actuator/metrics/{name}", timeout=3) as resp:
                body = json.loads(resp.read().decode("utf-8"))
            val = next((m["value"] for m in body.get("measurements", []) if m["statistic"] == "COUNT"), None)
            if val is not None:
                out[key] = float(val)
        except Exception:
            pass
    return out


def delta(before: dict, after: dict) -> dict[str, float]:
    return {f"{k}Delta": round(after.get(k, 0) - before.get(k, 0), 2) for k in after}


def percentile(values: list[float], ratio: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, int(len(ordered) * ratio))], 2)


def wait_health(timeout: float = 120) -> None:
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(BASE + "/actuator/health", timeout=2) as resp:
                if resp.status == 200:
                    return
        except Exception:
            pass
        time.sleep(0.5)
    raise SystemExit("app did not become healthy")


def compose_up(env_overrides: dict[str, str]) -> None:
    env = os.environ.copy()
    env.update(env_overrides)
    proc = subprocess.run(["docker", "compose", "up", "-d"], cwd=PROJECT_ONE, env=env,
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=180)
    if proc.returncode != 0:
        raise SystemExit(f"docker compose up failed: {proc.stderr[-500:]}")
    wait_health()


def docker(*args: str, timeout: int = 30) -> str:
    proc = subprocess.run(["docker", *args], capture_output=True, text=True, encoding="utf-8",
                          errors="replace", timeout=timeout)
    if proc.returncode != 0:
        raise SystemExit(f"docker failed: {proc.stderr[-300:]}")
    return proc.stdout.strip()


def redis(redis_container: str, *args: str) -> str:
    return docker("exec", redis_container, "redis-cli", *args)


def cache_probe_payload(request_id: str) -> dict:
    """缓存可达的轻量探针（条件维度，v2 估算 query_cost≈8627≥5000）；不用被成本准入 bypass 的 KPI。"""
    return {"requestId": request_id, "metricId": "sales_order_count", "groupBy": ["product"],
            "filters": [{"field": "region", "op": "EQ", "value": "华东"},
                        {"field": "industry", "op": "EQ", "value": "制造"}],
            "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": 100}


def heavy_payload(request_id: str, limit: int) -> dict:
    return {"requestId": request_id, "metricId": "ticket_backlog_count", "groupBy": ["region"],
            "filters": [], "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": limit}


def heavy_long_payload(request_id: str, limit: int) -> dict:
    """更重的全窗口三列分组（实测 ~1.7s），用于触发 1s SQL 执行超时。"""
    return {"requestId": request_id, "metricId": "ticket_backlog_count",
            "groupBy": ["region", "industry", "priority"], "filters": [],
            "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": limit}


def query(token: str, payload: dict, request_id: str, timeout: float = 30) -> tuple[float, int, dict]:
    return http_json("POST", "/api/v1/queries", dict(payload, requestId=request_id), token,
                     headers={"X-Request-Id": request_id}, timeout=timeout)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--redis-container", default="enterprise-ops-platform-redis-1")
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()
    report: dict = {
        "name": "m5_overload_check",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"], cwd=PROJECT_ONE,
                                    capture_output=True, text=True).stdout.strip(),
        "env": OVERLOAD_ENV,
    }

    compose_up(OVERLOAD_ENV)
    redis(args.redis_container, "FLUSHDB")
    token = login()
    # 1) 预热缓存可达查询（第一次 miss、第二次 hit；成本准入后不能用会被 bypass 的 KPI）
    _, _, w1 = query(token, cache_probe_payload("placeholder"), f"m5-warm-{uuid.uuid4().hex[:6]}-1")
    _, _, w2 = query(token, cache_probe_payload("placeholder"), f"m5-warm-{uuid.uuid4().hex[:6]}-2")
    report["warm"] = {"firstCode": w1.get("code"), "secondCode": w2.get("code")}

    # 2) 30 个不同 limit 的重查询同时打进来（都是 cache miss）
    heavy_requests = 30
    burst_payloads = [heavy_payload("placeholder", 100 - i) for i in range(heavy_requests)]
    burst_token = token

    def burst_one(i: int):
        rid = f"m5-heavy-{i}-{uuid.uuid4().hex[:6]}"
        return {"i": i, **dict(zip(("latencyMs", "httpStatus", "body"),
                                    query(burst_token, burst_payloads[i], rid, timeout=30)))}

    c0 = read_counters()
    t0 = time.perf_counter()
    pool = concurrent.futures.ThreadPoolExecutor(max_workers=heavy_requests)
    burst_futures = [pool.submit(burst_one, i) for i in range(heavy_requests)]
    time.sleep(0.20)  # 让 30 个请求都进入：2 执行 / 8 排队 / 其余被拒
    c1 = read_counters()
    t_probe_start = time.perf_counter()

    # 3) 过载窗口内探针：登录 / 指标目录 / 指标管理视图 / 5 个缓存命中查询
    probes = {}
    lat, st, body = http_json("POST", "/api/v1/auth/login",
                              {"username": "demo_ops_admin", "password": "demo-only"})
    probes["login"] = {"latencyMs": round(lat, 2), "ok": st == 200 and body.get("code") == 0}
    lat, st, body = http_json("GET", "/api/v1/metrics", token=token)
    probes["metricsList"] = {"latencyMs": round(lat, 2), "ok": st == 200 and body.get("code") == 0,
                             "count": len(body.get("data") or []) if isinstance(body.get("data"), list) else None}
    lat, st, body = http_json("GET", "/api/v1/metrics/admin/sales_order_count", token=token)
    probes["metricAdminView"] = {"latencyMs": round(lat, 2), "ok": st == 200 and body.get("code") == 0}
    hit_latencies = []
    hit_codes = []
    for i in range(5):
        lat, st, body = query(token, cache_probe_payload("placeholder"), f"m5-probe-hit-{i}-{uuid.uuid4().hex[:6]}")
        hit_latencies.append(lat)
        hit_codes.append(body.get("code"))
    probes["cacheHits"] = {"count": 5, "latenciesMs": [round(x, 2) for x in hit_latencies],
                           "codes": hit_codes,
                           "p50Ms": round(statistics.median(hit_latencies), 2),
                           "maxMs": round(max(hit_latencies), 2)}
    c2 = read_counters()
    probe_seconds = round(time.perf_counter() - t_probe_start, 3)

    # 4) 收集 burst 结果
    outcomes = [f.result() for f in burst_futures]
    pool.shutdown(wait=True)
    burst_seconds = round(time.perf_counter() - t0, 3)
    codes: dict[str, int] = {}
    for o in outcomes:
        code = str(o["body"].get("code"))
        codes[code] = codes.get(code, 0) + 1
    latencies = sorted(o["latencyMs"] for o in outcomes)
    successes = [o for o in outcomes if o["body"].get("code") == 0]
    class_counts = {"success": len(successes),
                    "quotaExceeded": codes.get("10016", 0),
                    "timeout": codes.get("10008", 0),
                    "other": sum(v for k, v in codes.items() if k not in ("0", "10016", "10008"))}
    c3 = read_counters()

    # 5) 过载后恢复：普通未命中查询 + 5 个缓存命中（看 execute Δ0）
    time.sleep(0.8)
    recovery_lat, _, recovery = query(token, cache_probe_payload("placeholder"), f"m5-recover-{uuid.uuid4().hex[:6]}")
    # 未命中的轻查询：改 limit=90 → 新 key → miss → 正常回源
    miss_payload = dict(cache_probe_payload("placeholder"), limit=90)
    miss_lat, _, miss_body = query(token, miss_payload, f"m5-recover-miss-{uuid.uuid4().hex[:6]}")
    c4 = read_counters()
    post_hit_codes = []
    post_hit_lat = []
    for i in range(5):
        lat, st, body = query(token, cache_probe_payload("placeholder"), f"m5-post-hit-{i}-{uuid.uuid4().hex[:6]}")
        post_hit_lat.append(lat)
        post_hit_codes.append(body.get("code"))
    c5 = read_counters()

    report.update({
        "burst": {
            "requests": heavy_requests, "elapsedSeconds": burst_seconds,
            "codes": codes, "classCounts": class_counts,
            "latencyMs": {"p50": percentile(latencies, 0.5), "p95": percentile(latencies, 0.95),
                          "max": round(max(latencies), 2)},
            "fastRejectLatenciesMs": sorted(round(o["latencyMs"], 1) for o in outcomes
                                            if o["body"].get("code") == 10016)[:10],
            "successTicketCount": len(successes),
            "metricsDelta": delta(c0, c3),
        },
        "probesDuringOverload": {
            "afterBurstStartSeconds": 0.20, "probeWindowSeconds": probe_seconds, "probes": probes,
            "countersDeltaDuringProbes": delta(c1, c2),
        },
        "afterBurst": {
            "recoveryLightQuery": {"code": recovery.get("code"), "latencyMs": round(recovery_lat, 2)},
            "recoveryMissQuery": {"code": miss_body.get("code"), "latencyMs": round(miss_lat, 2)},
            "cacheHitOnly": {"codes": post_hit_codes,
                             "latenciesMs": [round(x, 2) for x in post_hit_lat],
                             "metricsDelta": delta(c4, c5)},
        },
    })

    # 6) SQL 执行超时（QUERY_EXECUTION_TIMEOUT_SECONDS=1，重查询 > 1s）
    # 排队超时要大于 SQL 超时，才能观察到 SQL 执行超时（否则 future.get 先按排队超时返回）。
    timeout_env = dict(OVERLOAD_ENV, QUERY_EXECUTION_TIMEOUT_SECONDS="1", QUERY_QUEUE_TIMEOUT_MS="6000")
    compose_up(timeout_env)
    redis(args.redis_container, "FLUSHDB")
    token = login()
    t_start = time.perf_counter()
    sql_tl = []
    sql_codes = []
    sql_messages = []
    sql_reasons = []
    for i in range(2):
        lat, _, body = query(token, heavy_long_payload("placeholder", 100 - i),
                             f"m5-sql-timeout-{i}-{uuid.uuid4().hex[:6]}", timeout=20)
        sql_tl.append(round(lat, 1))
        sql_codes.append(body.get("code"))
        sql_messages.append(body.get("message"))
        sql_reasons.append(body.get("reason"))
    timeout_report = {"codes": sql_codes, "latenciesMs": sql_tl,
                      "messages": sql_messages, "reasons": sql_reasons}
    # 读 query.execution.timeout 的绝对值
    try:
        with urllib.request.urlopen(BASE + "/actuator/metrics/query.execution.timeout", timeout=3) as resp:
            m = json.loads(resp.read().decode("utf-8"))
        timeout_report["executionTimeoutCounter"] = next(
            (x["value"] for x in m.get("measurements", []) if x["statistic"] == "COUNT"), None)
    except Exception:
        timeout_report["executionTimeoutCounter"] = None
    report["sqlTimeout"] = timeout_report

    compose_up({})  # 恢复默认 env
    report["restoredDefaultConfig"] = True
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))
    print(f"\nwritten: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
