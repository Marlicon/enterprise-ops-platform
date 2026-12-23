"""M4 边界验收：口径版本 / 数据版本失效 + Redis+Lua 固定窗口限流。

做三件事（会重启 app 容器换 env；不写业务表；metric_definition.version 临时 +1 后还原）：
A. 口径版本失效：预热 sales_order_count 结果缓存 → metric_definition.version +1 并清指标定义缓存
   → 同请求不命中旧 key（hit 0、miss/load/execute +1）→ 还原版本。
B. datasetVersion 失效：默认版本下预热缓存 → 重启 app 设 DATASET_VERSION=sentinelops_data_v1_m4alt
   → 同请求不命中默认版本旧 key（hit 0、miss/load/execute +1；Redis 里旧 key 仍在）→ 恢复默认 env。
C. 限流：QUERY_MAX_REQUESTS_PER_MINUTE=20 启动 → 同一自然分钟内并发 50 个请求 → 恰好 20 放行 / 30 返回
   RATE_LIMITED(10014)；进入下一自然分钟后 5 个请求全部放行（固定窗口语义）。

用法：python -X utf8 tools/m4_boundaries_check.py --output Plan/evidence/m4_boundaries_20261218.json
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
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
    ("query.result_cache.hit", "hit"),
    ("query.result_cache.miss", "miss"),
    ("query.result_cache.empty_hit", "emptyHit"),
    ("query.result_cache.load", "load"),
    ("query.result_cache.claim", "claim"),
    ("query.result_cache.bypass", "bypass"),
    ("query.result_cache.degrade", "degrade"),
    ("query.stage.execute", "sqlExecute"),
    ("query.stage.cost_gate", "costGate"),
]


def http_json(method: str, path: str, payload: dict | None = None, token: str | None = None,
              request_id: str | None = None, timeout: float = 30) -> tuple[int, dict]:
    headers, data = {}, None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload).encode("utf-8")
    if token:
        headers["Authorization"] = token
    if request_id:
        headers["X-Request-Id"] = request_id
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            return resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            return exc.code, (json.loads(raw) if raw else {})
        except ValueError:
            return exc.code, {}


def login(username: str) -> str:
    status, body = http_json("POST", "/api/v1/auth/login", {"username": username, "password": "demo-only"})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed {username}: {body}")
    return body["data"]["token"]


def read_counters() -> dict[str, float]:
    out = {}
    for name, key in COUNTERS:
        try:
            with urllib.request.urlopen(f"{BASE}/actuator/metrics/{name}", timeout=3) as resp:
                body = json.loads(resp.read().decode("utf-8"))
            val = next((m["value"] for m in body.get("measurements", []) if m["statistic"] == "COUNT"), None)
            if val is not None:
                out[key] = float(val)
        except Exception:
            pass
    return out


def delta(before: dict, after: dict) -> dict[str, float]:
    return {f"{k}Delta": round(after.get(k, 0) - before.get(k, 0), 2) for k in after}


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
        raise SystemExit(f"docker {' '.join(args[:3])} failed: {proc.stderr[-300:]}")
    return proc.stdout.strip()


def mysql(mysql_container: str, sql: str) -> str:
    return docker("exec", "-e", "MYSQL_PWD=change-me-root", mysql_container,
                  "mysql", "-uroot", "-N", "--raw", "-e", sql)


def redis(redis_container: str, *args: str) -> str:
    return docker("exec", redis_container, "redis-cli", *args)


def kpi_payload(request_id: str) -> dict:
    return {"requestId": request_id, "metricId": "sales_order_count", "groupBy": [], "filters": [],
            "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": 100}


def probe_query(token: str, tag: str) -> dict:
    rid = f"m4b-{tag}-{uuid.uuid4().hex[:8]}"
    before = read_counters()
    status, body = http_json("POST", "/api/v1/queries", kpi_payload(rid), token, rid)
    after = read_counters()
    rows = ((body.get("data") or {}).get("rows") or []) if isinstance(body.get("data"), dict) else []
    return {"ok": status == 200 and body.get("code") == 0, "code": body.get("code"),
            "rows": len(rows), "total": sum(float(r.get("total") or 0) for r in rows),
            "delta": delta(before, after)}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mysql-container", default="enterprise-ops-platform-mysql-1")
    ap.add_argument("--redis-container", default="enterprise-ops-platform-redis-1")
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()
    report: dict = {
        "name": "m4_boundaries_check",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"], cwd=PROJECT_ONE,
                                    capture_output=True, text=True).stdout.strip(),
    }

    # 恢复默认 env（保证下面 A 的基线是默认配置）
    compose_up({})

    # ---------- A. 口径版本失效 ----------
    print("=== A. metric version invalidation ===", flush=True)
    redis(args.redis_container, "FLUSHDB")
    token = login("demo_ops_admin")
    a = {"warm1": probe_query(token, "a-warm1"), "warm2": probe_query(token, "a-warm2")}
    old_version = mysql(args.mysql_container,
                        "SELECT version FROM gateway_db.metric_definition WHERE metric_name='sales_order_count'").strip()
    mysql(args.mysql_container,
          "UPDATE gateway_db.metric_definition SET version = version + 1 WHERE metric_name='sales_order_count'")
    redis(args.redis_container, "DEL", "metric:def:sales_order_count")
    try:
        a["afterVersionBump"] = probe_query(token, "a-bumped")
    finally:
        mysql(args.mysql_container,
              f"UPDATE gateway_db.metric_definition SET version = {int(old_version)} WHERE metric_name='sales_order_count'")
        redis(args.redis_container, "DEL", "metric:def:sales_order_count")
    a["oldVersion"] = int(old_version)
    a["newVersion"] = int(old_version) + 1
    report["metricVersion"] = a
    print(f"  warm2: hitΔ={a['warm2']['delta'].get('hitDelta')} execΔ={a['warm2']['delta'].get('sqlExecuteDelta')}")
    print(f"  version {old_version}->{int(old_version)+1}: hitΔ={a['afterVersionBump']['delta'].get('hitDelta')} "
          f"missΔ={a['afterVersionBump']['delta'].get('missDelta')} "
          f"loadΔ={a['afterVersionBump']['delta'].get('loadDelta')} "
          f"execΔ={a['afterVersionBump']['delta'].get('sqlExecuteDelta')} total={a['afterVersionBump']['total']}")

    # ---------- B. datasetVersion 失效 ----------
    print("=== B. datasetVersion invalidation ===", flush=True)
    redis(args.redis_container, "FLUSHDB")
    token = login("demo_ops_admin")
    b = {"warm1": probe_query(token, "b-warm1"), "warm2": probe_query(token, "b-warm2")}
    old_keys = [k for k in redis(args.redis_container, "--scan", "--pattern", "query:result:v1:*").splitlines() if k]
    old_ttl = int(redis(args.redis_container, "TTL", old_keys[0]).strip()) if old_keys else None
    b["redisBeforeRestart"] = {"cacheKeys": len(old_keys), "ttlSeconds": old_ttl}
    # 用另一个 datasetVersion 重启 app（同 Redis，旧 key 仍在）
    compose_up({"DATASET_VERSION": "sentinelops_data_v1_m4alt"})
    token_alt = login("demo_ops_admin")
    b["afterDatasetSwitch"] = probe_query(token_alt, "b-alt")
    keys_after = [k for k in redis(args.redis_container, "--scan", "--pattern", "query:result:v1:*").splitlines() if k]
    b["redisAfterAltQuery"] = {"cacheKeys": len(keys_after)}
    # 恢复默认 datasetVersion 的 app
    compose_up({})
    report["datasetVersion"] = b
    print(f"  warm2: hitΔ={b['warm2']['delta'].get('hitDelta')} execΔ={b['warm2']['delta'].get('sqlExecuteDelta')}; "
          f"oldKeys={len(old_keys)} ttl={old_ttl}")
    print(f"  after switch: hitΔ={b['afterDatasetSwitch']['delta'].get('hitDelta')} "
          f"missΔ={b['afterDatasetSwitch']['delta'].get('missDelta')} "
          f"loadΔ={b['afterDatasetSwitch']['delta'].get('loadDelta')} "
          f"execΔ={b['afterDatasetSwitch']['delta'].get('sqlExecuteDelta')}; keys {len(old_keys)}->{len(keys_after)}")

    # ---------- C. Redis+Lua 固定窗口限流 ----------
    print("=== C. rate limit (Lua fixed minute window) ===", flush=True)
    # 让 50 个并发请求都先过舱壁（否则会被 QUOTA_EXCEEDED 10016 提前拒绝，到不了限流器）
    compose_up({"QUERY_MAX_REQUESTS_PER_MINUTE": "20",
                "QUERY_MAX_CONCURRENT": "64",
                "QUERY_POOL_SIZE": "32",
                "QUERY_QUEUE_CAPACITY": "64",
                "QUERY_QUEUE_TIMEOUT_MS": "5000"})
    redis(args.redis_container, "FLUSHDB")
    token = login("demo_ops_admin")
    # 等到自然分钟刚过 1s 再开始，避免跨窗口
    time.sleep(max(0.0, 60 - (time.time() % 60) + 1.0))
    start_minute = int(time.time() // 60)

    def fire(seq: int):
        rid = f"m4b-rate-{seq}-{uuid.uuid4().hex[:6]}"
        status, body = http_json("POST", "/api/v1/queries", kpi_payload(rid), token, rid)
        return status, body.get("code"), body.get("reason")

    with concurrent.futures.ThreadPoolExecutor(max_workers=20) as pool:
        outcomes = list(pool.map(fire, range(50)))
    allowed = sum(1 for _, code, _ in outcomes if code == 0)
    rate_limited = sum(1 for _, code, _ in outcomes if code == 10014)
    others = [c for _, c, _ in outcomes if c not in (0, 10014)]
    first_window = {"minuteEpoch": start_minute, "requests": 50, "allowed": allowed,
                    "rateLimited": rate_limited, "otherCodes": others}
    # 等下一个自然分钟
    time.sleep(max(0.0, 60 - (time.time() % 60) + 1.2))
    second = [fire(1000 + i) for i in range(5)]
    allowed2 = sum(1 for _, code, _ in second if code == 0)
    second_window = {"minuteEpoch": int(time.time() // 60), "requests": 5, "allowed": allowed2,
                     "codes": [code for _, code, _ in second]}
    report["rateLimit"] = {
        "limit": 20,
        "env": {"QUERY_MAX_REQUESTS_PER_MINUTE": "20", "QUERY_MAX_CONCURRENT": "64",
                "QUERY_POOL_SIZE": "32", "QUERY_QUEUE_CAPACITY": "64", "QUERY_QUEUE_TIMEOUT_MS": "5000"},
        "firstWindow": first_window, "secondWindow": second_window,
    }
    print(f"  first window: allowed={allowed} rateLimited={rate_limited} others={others}")
    print(f"  next window: allowed={allowed2}/5 codes={second_window['codes']}")

    # 恢复默认配置
    compose_up({})
    report["restoredDefaultConfig"] = True

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\nwritten: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
