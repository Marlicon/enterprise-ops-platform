"""M3 MySQL 读路径对照（v2）：慢场景（成本闸门允许的重指标查询）与 M2 四场景回归。

用法（先启动服务，必要时用 env 提高限流；顺序：优化前跑一次 → 加索引 → 再跑一次）：
    python -X utf8 tools/run_m3_readpath_bench.py --label before --output Plan/evidence/m3_readpath_before.json
    python -X utf8 tools/run_m3_readpath_bench.py --label after  --output Plan/evidence/m3_readpath_after.json

每个场景：预热 5 次 → 并发 10 × 200 个唯一 requestId 请求；记 p50/p95/p99/吞吐/成功率，
以及 `query.stage.execute`（真实业务 SELECT 次数）等 Actuator 增量。
"""
from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import json
import statistics
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

PROJECT_ONE = Path(__file__).resolve().parents[1]

# 成本闸门（max rows 100000 / max cost 5000）当前允许的“重指标”查询是 M3 的慢场景候选；
# 末尾 4 个是 M2 基线场景，用于确认优化没有把原本快的查询拖慢。
SCENARIOS = {
    "active_10d_region": {
        "user": "demo_ops_admin",
        "title": "重指标·active_contract_amount 10 天按区域",
        "metric": "active_contract_amount", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-21", "end": "2026-09-30"}, "expectRows": 6,
    },
    "active_30d_region": {
        "user": "demo_ops_admin",
        "title": "重指标·active_contract_amount 30 天按区域（30 天趋势/总览）",
        "metric": "active_contract_amount", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 6,
    },
    "backlog_7d_region": {
        "user": "demo_ops_admin",
        "title": "重指标·ticket_backlog_count 7 天按区域",
        "metric": "ticket_backlog_count", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-24", "end": "2026-09-30"}, "expectRows": 6,
    },
    "backlog_7d_region_industry": {
        "user": "demo_ops_admin",
        "title": "重指标·ticket_backlog_count 7 天区域×行业热力",
        "metric": "ticket_backlog_count", "groupBy": ["region", "industry"], "filters": [],
        "timeRange": {"start": "2026-09-24", "end": "2026-09-30"}, "expectRows": 36,
    },
    "backlog_30d_region": {
        "user": "demo_ops_admin",
        "title": "重指标·ticket_backlog_count 30 天按区域（30 天趋势/总览）",
        "metric": "ticket_backlog_count", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 6,
    },
    "manager_active_30d_region": {
        "user": "demo_manager",
        "title": "客户经理作用域·active_contract_amount 30 天按区域",
        "metric": "active_contract_amount", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 5,
    },
    "enterprise_backlog_30d_region": {
        "user": "demo_enterprise_admin",
        "title": "企业管理员作用域·ticket_backlog_count 30 天按区域",
        "metric": "ticket_backlog_count", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 1,
    },
    # ---- M2 基线四场景（回归） ----
    "kpi_card": {
        "user": "demo_ops_admin", "title": "M2·KPI 卡片（全窗口订单总量）",
        "metric": "sales_order_count", "groupBy": [], "filters": [],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "expectRows": 1,
    },
    "trend_30d": {
        "user": "demo_ops_admin", "title": "M2·30 天趋势（每日订单量）",
        "metric": "sales_order_count", "groupBy": ["stat_date"], "filters": [],
        # v2 快照 2026-09 仅 12 个有订单日期（v1 为 24）。
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 12,
    },
    "region_heatmap": {
        "user": "demo_ops_admin", "title": "M2·区域热力（区域×行业工单量）",
        "metric": "ticket_count", "groupBy": ["region", "industry"], "filters": [],
        # v2：6 大区 × 6 行业（v1 为 33 个有量组合）。
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 36,
    },
    "filtered_dimension": {
        "user": "demo_ops_admin", "title": "M2·条件维度查询（华东·制造 各产品订单量）",
        "metric": "sales_order_count", "groupBy": ["product"],
        "filters": [{"field": "region", "op": "EQ", "value": "华东"},
                    {"field": "industry", "op": "EQ", "value": "制造"}],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "expectRows": 8,
    },
}

COUNTERS = [
    ("query.stage.execute", "sqlExecute"),
    ("query.stage.cost_gate", "costGate"),
    ("query.cost.explain.cache.hit", "explainCacheHit"),
    ("query.cost.gate.allow", "costGateAllow"),
    ("query.cost.gate.reject", "costGateReject"),
    ("query.isolation.rejected", "isolationRejected"),
]


def http_json(method: str, url: str, payload: dict | None = None, token: str | None = None,
              request_id: str | None = None, timeout: float = 30) -> tuple[int, dict]:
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
            return exc.code, {}


def login(base: str, username: str, password: str) -> str:
    status, body = http_json("POST", f"{base}/api/v1/auth/login",
                             {"username": username, "password": password})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed for {username}: http={status} body={body}")
    return body["data"]["token"]


def payload_for(name: str, request_id: str) -> dict:
    s = SCENARIOS[name]
    return {"requestId": request_id, "metricId": s["metric"], "groupBy": s["groupBy"],
            "filters": s["filters"], "timeRange": s["timeRange"], "limit": 100}


def query_once(base: str, token: str, name: str, request_id: str) -> tuple[float, bool, int, list]:
    started = time.perf_counter()
    status, body = http_json("POST", f"{base}/api/v1/queries",
                             payload_for(name, request_id), token, request_id, timeout=30)
    elapsed = (time.perf_counter() - started) * 1000
    data = body.get("data") if isinstance(body.get("data"), dict) else {}
    rows = data.get("rows") or []
    ok = status == 200 and body.get("code") == 0 and len(rows) == SCENARIOS[name]["expectRows"]
    return elapsed, ok, (body.get("code") or 0), rows


def read_counters(base: str) -> dict[str, float]:
    out = {}
    for name, key in COUNTERS:
        try:
            with urllib.request.urlopen(f"{base}/actuator/metrics/{name}", timeout=3) as resp:
                body = json.loads(resp.read().decode("utf-8"))
            val = next((m.get("value") for m in body.get("measurements", [])
                        if m.get("statistic") == "COUNT"), None)
            if val is not None:
                out[key] = float(val)
        except Exception:
            pass
    return out


def percentile(values: list[float], ratio: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, int(len(ordered) * ratio))], 2)


def run_load(base: str, token: str, name: str, concurrency: int, requests: int,
             run_id: str) -> dict:
    def task(seq: int):
        return query_once(base, token, name, f"m3-{name}-{run_id}-{seq}")

    started = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=concurrency) as pool:
        outcomes = list(pool.map(task, range(requests)))
    elapsed = time.perf_counter() - started
    lat = [o[0] for o in outcomes]
    ok = sum(1 for o in outcomes if o[1])
    return {
        "concurrency": concurrency, "requests": requests, "successes": ok,
        "errors": requests - ok, "errorRate": round((requests - ok) / requests, 4),
        "throughputPerSecond": round(requests / elapsed, 2) if elapsed else 0,
        "elapsedSeconds": round(elapsed, 3),
        "p50Ms": round(statistics.median(lat), 2),
        "p95Ms": percentile(lat, 0.95), "p99Ms": percentile(lat, 0.99),
        "maxMs": round(max(lat), 2),
        "meanMs": round(statistics.mean(lat), 2),
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://127.0.0.1:8080")
    ap.add_argument("--label", default="before")
    ap.add_argument("--concurrency", type=int, default=10)
    ap.add_argument("--requests", type=int, default=200)
    ap.add_argument("--warmup", type=int, default=5)
    ap.add_argument("--output", type=Path, required=True)
    ap.add_argument("--scenarios", default=",".join(SCENARIOS))
    args = ap.parse_args()
    args.url = args.url.rstrip("/")
    names = [s.strip() for s in args.scenarios.split(",") if s.strip()]
    run_id = uuid.uuid4().hex[:8]

    tokens: dict[str, str] = {}
    report = {
        "name": "m3_readpath_bench", "label": args.label,
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "runId": run_id,
        "gitCommit": __import__("subprocess").run(
            ["git", "rev-parse", "HEAD"], cwd=PROJECT_ONE,
            capture_output=True, text=True).stdout.strip(),
        "method": (f"预热 {args.warmup} 次 → 并发 {args.concurrency} × {args.requests} 个唯一 requestId；"
                   "每场景热态（不重启、不 FLUSHDB）"),
        "scenarios": {},
    }
    for name in names:
        spec = SCENARIOS[name]
        user = spec["user"]
        if user not in tokens:
            tokens[user] = login(args.url, user, "demo-only")
        token = tokens[user]
        # 预热
        warm_ok = True
        sample_rows: list = []
        for i in range(args.warmup):
            _, ok, _, rows = query_once(args.url, token, name, f"m3-{name}-{run_id}-warmup-{i}")
            warm_ok = warm_ok and ok
            if i == 0:
                sample_rows = rows
        canonical = json.dumps(sorted(sample_rows, key=lambda r: json.dumps(r, sort_keys=True)),
                               ensure_ascii=False, sort_keys=True)
        total = sum(float(r.get("total") or 0) for r in sample_rows if r.get("total") is not None)
        before = read_counters(args.url)
        load = run_load(args.url, token, name, args.concurrency, args.requests, run_id)
        after = read_counters(args.url)
        deltas = {f"{k}Delta": round(after.get(k, 0) - before.get(k, 0), 2) for _, k in COUNTERS}
        report["scenarios"][name] = {
            "title": spec["title"], "user": user,
            "payload": payload_for(name, "<unique per request>"),
            "warmupOk": warm_ok,
            "sampleRowCount": len(sample_rows),
            "sampleResultHash": hashlib.sha256(canonical.encode("utf-8")).hexdigest()[:16],
            "sampleTotal": round(total, 2),
            "warmLoad": load,
            "metricsDelta": deltas,
        }
        print(f"{name:30} p50={load['p50Ms']:7.2f} p95={load['p95Ms']:7.2f} "
              f"p99={load['p99Ms']:7.2f} thr={load['throughputPerSecond']:6.2f}/s "
              f"ok={load['successes']}/{load['requests']} sqlΔ={deltas['sqlExecuteDelta']:.0f}",
              flush=True)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\nwritten: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
