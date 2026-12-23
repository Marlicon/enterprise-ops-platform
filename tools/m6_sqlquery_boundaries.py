"""M6 sql-query 边界验收：共享限流（SQL_RATE_LIMITED）与 SQL 执行超时（SQL_TIMEOUT）。

A. 共享查询限流：QUERY_MAX_REQUESTS_PER_MINUTE=5，同一自然分钟内依次发 3 个 /api/v1/queries +
   3 个 /api/v1/agent/sql-query → 前 5 个放行、第 6 个 sql-query 返回 429 SQL_RATE_LIMITED；
   再发 /api/v1/queries 也 429（同一 actor 配额，Text2SQL 未绕过限流）。
B. SQL 执行超时：QUERY_EXECUTION_TIMEOUT_SECONDS=1、成本/扫描阈值临时放宽 → 3 表 JOIN COUNT(*)
   超过 1s → 504 SQL_TIMEOUT，审计 status=TIMEOUT / error_reason=SQL_TIMEOUT。

用法：python -X utf8 tools/m6_sqlquery_boundaries.py --output Plan/evidence/m6_sqlquery_boundaries_20261218.json
"""
from __future__ import annotations

import argparse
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
MYSQL_CONTAINER = "enterprise-ops-platform-mysql-1"
REDIS_CONTAINER = "enterprise-ops-platform-redis-1"


def http_json(method: str, path: str, payload: dict | None = None, token: str | None = None,
              request_id: str | None = None, timeout: float = 30) -> tuple[float, int, dict, dict]:
    headers = {}
    data = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload).encode("utf-8")
    if token:
        headers["Authorization"] = token
    if request_id:
        headers["X-Request-Id"] = request_id
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            return (time.perf_counter() - started) * 1000, resp.status, (json.loads(raw) if raw else {}), dict(resp.headers)
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            body = json.loads(raw) if raw else {}
        except ValueError:
            body = {}
        return (time.perf_counter() - started) * 1000, exc.code, body, dict(exc.headers)


def login(username: str = "demo_ops_admin") -> str:
    _, status, body, _ = http_json("POST", "/api/v1/auth/login", {"username": username, "password": "demo-only"})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed: {body}")
    return body["data"]["token"]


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


def redis_flush() -> None:
    subprocess.run(["docker", "exec", REDIS_CONTAINER, "redis-cli", "FLUSHDB"],
                   capture_output=True, timeout=30)


def mysql_json(sql: str) -> list:
    proc = subprocess.run(
        ["docker", "exec", "-e", "MYSQL_PWD=change-me-root", MYSQL_CONTAINER,
         "mysql", "-uroot", "-N", "--raw", "--default-character-set=utf8mb4", "business_db", "-e", sql],
        capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30)
    if proc.returncode != 0:
        raise SystemExit(f"mysql failed: {proc.stderr[-300:]}")
    return [json.loads(line) for line in proc.stdout.splitlines() if line.strip()]


def kpi_payload(request_id: str) -> dict:
    return {"requestId": request_id, "metricId": "sales_order_count", "groupBy": [], "filters": [],
            "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": 100}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()
    run = uuid.uuid4().hex[:8]
    report: dict = {
        "name": "m6_sqlquery_boundaries",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"], cwd=PROJECT_ONE,
                                    capture_output=True, text=True).stdout.strip(),
        "runId": run,
    }

    # ---------- A. 共享限流：同一 OPS actor 配额被 /queries 与 /sql-query 共用 ----------
    print("=== A. shared rate limit (5/min) ===", flush=True)
    compose_up({"QUERY_MAX_REQUESTS_PER_MINUTE": "5"})
    redis_flush()
    token = login()
    time.sleep(max(0.0, 60 - (time.time() % 60) + 1.0))  # 自然分钟刚过
    seq = 0

    def call(tag: str, path: str, payload: dict) -> dict:
        nonlocal seq
        seq += 1
        rid = f"m6b-{run}-{seq:02d}-{tag}"
        lat, status, body, headers = http_json("POST", path, payload, token, request_id=rid)
        return {"tag": tag, "requestId": rid, "http": status, "code": body.get("code"),
                "reason": body.get("reason"), "message": body.get("message"),
                "retryable": body.get("retryable"), "latencyMs": round(lat, 2),
                "retryAfter": headers.get("Retry-After") or headers.get("retry-after")}

    calls = []
    for i in range(3):
        rid = f"m6b-{run}-q{i}"
        calls.append(call(f"query-{i + 1}", "/api/v1/queries", kpi_payload(rid)))
    sql_payload = {"sql": "SELECT id FROM sales_order LIMIT 1"}
    for i in range(3):
        calls.append(call(f"sql-{i + 1}", "/api/v1/agent/sql-query", sql_payload))
    calls.append(call("query-after-limit", "/api/v1/queries", kpi_payload(f"m6b-{run}-q-after")))

    first_five_ok = all(c["http"] == 200 and c["code"] == 0 for c in calls[:5])
    sixth = calls[5]
    seventh = calls[6]
    rate_ok = (first_five_ok and sixth["http"] == 429 and sixth["code"] == 10014
               and sixth["reason"] == "SQL_RATE_LIMITED" and sixth["retryable"] is True
               and seventh["http"] == 429 and seventh["code"] == 10014
               and seventh["reason"] == "query rate limit exceeded")
    report["sharedRateLimit"] = {"limit": 5, "calls": calls,
                                 "checks": {"firstFiveAllowed": first_five_ok,
                                            "sixthIsSqlRateLimited": sixth["reason"] == "SQL_RATE_LIMITED"
                                            and sixth["http"] == 429 and sixth["code"] == 10014,
                                            "existingQueryAlsoLimited": seventh["code"] == 10014},
                                 "passed": rate_ok}
    print("  calls:", [(c["tag"], c["http"], c["code"], c["reason"]) for c in calls], flush=True)

    # ---------- B. SQL 执行超时 ----------
    print("=== B. SQL execution timeout ===", flush=True)
    compose_up({"QUERY_EXECUTION_TIMEOUT_SECONDS": "1",
                "QUERY_MAX_QUERY_COST": "999999999",
                "QUERY_MAX_SCAN_ROWS": "999999999",
                "QUERY_MAX_REQUESTS_PER_MINUTE": "1000"})
    redis_flush()
    token = login()
    heavy_sql = ("SELECT SUM(o.total_amount) AS total_amount, COUNT(*) AS n FROM sales_order o "
                 "JOIN service_ticket t ON t.enterprise_id = o.enterprise_id "
                 "JOIN service_ticket t2 ON t2.enterprise_id = o.enterprise_id "
                 "JOIN service_ticket t3 ON t3.enterprise_id = o.enterprise_id")
    rid = f"m6b-{run}-timeout"
    lat, status, body, headers = http_json("POST", "/api/v1/agent/sql-query",
                                           {"sql": heavy_sql}, token, request_id=rid, timeout=25)
    timeout_ok = (status == 504 and body.get("code") == 10008 and body.get("reason") == "SQL_TIMEOUT"
                  and body.get("retryable") is True
                  and "timed out" in str(body.get("message", "")).lower())
    report["sqlTimeout"] = {"requestId": rid, "http": status, "code": body.get("code"),
                            "reason": body.get("reason"), "message": body.get("message"),
                            "retryable": body.get("retryable"), "latencyMs": round(lat, 2),
                            "audit": None, "passed": timeout_ok}
    audit = mysql_json(
        "SELECT JSON_OBJECT('query_id', query_id, 'status', status, 'error_reason', error_reason, "
        "'error_message', error_message, 'tables_hit', tables_hit, 'normalized_sql', normalized_sql, "
        "'execution_ms', execution_ms) FROM gateway_db.sql_query_audit "
        f"WHERE request_id = '{rid}'")
    report["sqlTimeout"]["audit"] = audit[0] if audit else None
    audit_ok = bool(audit and audit[0]["status"] == "TIMEOUT" and audit[0]["error_reason"] == "SQL_TIMEOUT"
                    and audit[0]["tables_hit"] == "sales_order,service_ticket")
    report["sqlTimeout"]["auditPassed"] = audit_ok
    print("  timeout call:", status, body.get("code"), body.get("reason"), round(lat, 1), "ms",
          "audit:", audit[0]["status"] if audit else None, flush=True)

    # 恢复默认 env
    compose_up({})
    redis_flush()
    report["restoredDefaultConfig"] = True
    report["allPassed"] = bool(rate_ok and timeout_ok and audit_ok)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"rateLimitPassed": rate_ok, "sqlTimeoutPassed": timeout_ok,
                      "timeoutAuditPassed": audit_ok, "allPassed": report["allPassed"]}, ensure_ascii=False))
    print(f"written: {args.output}")
    return 0 if report["allPassed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
