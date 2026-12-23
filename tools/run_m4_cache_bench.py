"""M4 结果缓存验收 + 冷/热对照（sentinelops_data_v2；2026-12-22 成本准入策略）。

前置：栈已启动；`QUERY_MAX_REQUESTS_PER_MINUTE` 足够高（压测用 100000），
其余用压测 env（结果缓存开启、默认 TTL 60s / 抖动 10s / 空哨兵 15s / 白名单 4 个高频指标）。

**成本准入（2026-12-22）**：命中/回源前用 QueryCostGate 的 EXPLAIN query_cost 估算准入；
`query.cost.min-estimated-cost` 默认 5000。便宜查询（KPI 单行 cost≈2327、日趋势 cost≈19、
区域热力 cost≈101）直接 bypass（不 claim/不写缓存）；筛选维度（≈8627）与 active/backlog
（≈10.7k–24.1k）才缓存。本脚本混合验证 bypass 与缓存两类：
  * bypass：cold/warm 均 bypass=200、hit=0、execute=200、不产生缓存 key；
  * cacheable：冷 single-flight 仅 1 次回源，热 hit=200/execute=0。

做四件事（每场景先 `FLUSHDB` 清 Redis 得到冷态，再登录）：
1. 冷缓存 c=10×200：single-flight —— 只允许 1 次回源（execute Δ1 / load Δ1 / claim Δ1），其余命中或等待；
2. 紧接热缓存 c=10×200：hit Δ200 / miss 0 / execute 0；
3. 变体不误命中：同指标不同 timeRange / filter / limit / groupBy 均 miss+回源，重复同变体则 hit；
4. 空结果哨兵 + bypass：不存在的结果第二次走空哨兵（empty_hit +1、execute 0）；
   未列入白名单的指标、带数据范围的角色都 bypass（不读不写共享缓存）。
另采样缓存 key 的 TTL（期望落在 [60,70] 秒）。

用法：python -X utf8 tools/run_m4_cache_bench.py --output Plan/evidence/m4_cache_bench_20261218.json
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import statistics
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

PROJECT_ONE = Path(__file__).resolve().parents[1]

SCENARIOS = {
    "kpi_card": {
        "cacheable": False,
        "title": "M2·KPI 卡片（sales_order_count 全窗口）",
        "metric": "sales_order_count", "groupBy": [], "filters": [],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "expectRows": 1,
    },
    "trend_30d": {
        "cacheable": False,
        "title": "M2·30 天趋势（sales_order_count × stat_date）",
        "metric": "sales_order_count", "groupBy": ["stat_date"], "filters": [],
        # v2 快照 2026-09 仅 12 个有订单日期（v1 为 24）。
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 12,
    },
    "region_heatmap": {
        "cacheable": False,
        "title": "M2·区域热力（ticket_count × region×industry）",
        "metric": "ticket_count", "groupBy": ["region", "industry"], "filters": [],
        # v2：6 大区 × 6 行业（v1 为 33 个有量组合）。
        "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "expectRows": 36,
    },
    "filtered_dimension": {
        "cacheable": True,
        "title": "M2·条件维度（sales_order_count 华东·制造 × product）",
        "metric": "sales_order_count", "groupBy": ["product"],
        "filters": [{"field": "region", "op": "EQ", "value": "华东"},
                    {"field": "industry", "op": "EQ", "value": "制造"}],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "expectRows": 8,
    },
    "active_10d_region": {
        "cacheable": True,
        "title": "M3·active_contract_amount 10d × region",
        "metric": "active_contract_amount", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-21", "end": "2026-09-30"}, "expectRows": 6,
    },
    "backlog_7d_region": {
        "cacheable": True,
        "title": "M3·ticket_backlog_count 7d × region",
        "metric": "ticket_backlog_count", "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-24", "end": "2026-09-30"}, "expectRows": 6,
    },
}

# 变体/空哨兵/角色 bypass 用重查询基准（v2 估算 query_cost≈107,588，高于缓存成本阈值）。
# 不能用 KPI 作变体基准：它按新策略直接 bypass，命不中/不缓存，验证不了 key 隔离与空哨兵。
VARIANT_BASE = {
    "title": "变体基准·ticket_backlog_count 30d×region",
    "metric": "ticket_backlog_count", "groupBy": ["region"], "filters": [],
    "timeRange": {"start": "2026-09-01", "end": "2026-09-30"}, "limit": 100,
}

COUNTERS = [
    ("query.result_cache.hit", "hit"),
    ("query.result_cache.miss", "miss"),
    ("query.result_cache.empty_hit", "emptyHit"),
    ("query.result_cache.load", "load"),
    ("query.result_cache.wait", "wait"),
    ("query.result_cache.wait_hit", "waitHit"),
    ("query.result_cache.wait_timeout", "waitTimeout"),
    ("query.result_cache.claim", "claim"),
    ("query.result_cache.bypass", "bypass"),
    ("query.result_cache.degrade", "degrade"),
    ("query.stage.execute", "sqlExecute"),
    ("query.stage.cost_gate", "costGate"),
    ("query.stage.audit_write", "auditWrite"),
    ("query.cost.explain.cache.hit", "explainCacheHit"),
]


def http_json(method: str, url: str, payload: dict | None = None, token: str | None = None,
              request_id: str | None = None, timeout: float = 30) -> tuple[int, dict]:
    headers, data = {}, None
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


def login(base: str, username: str, password: str = "demo-only") -> str:
    status, body = http_json("POST", f"{base}/api/v1/auth/login", {"username": username, "password": password})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed: {username} http={status} {body}")
    return body["data"]["token"]


def payload_for(spec: dict, request_id: str) -> dict:
    return {"requestId": request_id, "metricId": spec["metric"], "groupBy": spec["groupBy"],
            "filters": spec["filters"], "timeRange": spec["timeRange"], "limit": 100}


def query_once(base: str, token: str, payload: dict, request_id: str,
               timeout: float = 30) -> tuple[float, bool, int, list]:
    body = dict(payload, requestId=request_id)
    started = time.perf_counter()
    status, resp = http_json("POST", f"{base}/api/v1/queries", body, token, request_id, timeout)
    elapsed = (time.perf_counter() - started) * 1000
    data = resp.get("data") if isinstance(resp.get("data"), dict) else {}
    rows = data.get("rows") or []
    ok = status == 200 and resp.get("code") == 0
    return elapsed, ok, (resp.get("code") or 0), rows


def read_counters(base: str) -> dict[str, float]:
    out = {}
    for name, key in COUNTERS:
        try:
            with urllib.request.urlopen(f"{base}/actuator/metrics/{name}", timeout=3) as resp:
                body = json.loads(resp.read().decode("utf-8"))
            val = next((m["value"] for m in body.get("measurements", []) if m["statistic"] == "COUNT"), None)
            if val is not None:
                out[key] = float(val)
        except Exception:
            pass
    return out


def delta(before: dict, after: dict) -> dict[str, float]:
    # 某个 meter 可能在本窗口内才首次注册（before 中没有）→ 以 0 为基线。
    return {f"{k}Delta": round(after.get(k, 0) - before.get(k, 0), 2) for k in after}


def percentile(values: list[float], ratio: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    return round(ordered[min(len(ordered) - 1, int(len(ordered) * ratio))], 2)


def run_load(base: str, token: str, payload: dict, concurrency: int, requests: int,
             run_id: str, tag: str) -> dict:
    def task(seq: int):
        rid = f"m4-{tag}-{run_id}-{seq}"
        return query_once(base, token, payload, rid)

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
    }


class Docker:
    def __init__(self, redis_container: str):
        self.redis_container = redis_container

    def flushdb(self) -> None:
        proc = subprocess.run(["docker", "exec", self.redis_container, "redis-cli", "FLUSHDB"],
                              capture_output=True, text=True, timeout=30)
        if proc.returncode != 0:
            raise SystemExit(f"redis FLUSHDB failed: {proc.stderr}")

    def keys(self, pattern: str = "query:result:v1:*") -> list[str]:
        proc = subprocess.run(["docker", "exec", self.redis_container, "redis-cli", "--scan",
                               "--pattern", pattern], capture_output=True, text=True, timeout=30)
        return [line.strip() for line in proc.stdout.splitlines() if line.strip()]

    def ttl(self, key: str) -> int:
        proc = subprocess.run(["docker", "exec", self.redis_container, "redis-cli", "TTL", key],
                              capture_output=True, text=True, timeout=30)
        try:
            return int(proc.stdout.strip())
        except ValueError:
            return -999


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://127.0.0.1:8080")
    ap.add_argument("--concurrency", type=int, default=10)
    ap.add_argument("--requests", type=int, default=200)
    ap.add_argument("--redis-container", default="enterprise-ops-platform-redis-1")
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()
    base = args.url.rstrip("/")
    docker = Docker(args.redis_container)
    run_id = uuid.uuid4().hex[:8]
    report = {
        "name": "m4_result_cache_bench", "runId": run_id,
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"], cwd=PROJECT_ONE,
                                    capture_output=True, text=True).stdout.strip(),
        "method": ("每场景 FLUSHDB → 登录 → 冷负载(c=10×200 唯一 requestId) → 热负载(c=10×200)；"
                   "另做变体不误命中 / 空结果哨兵 / bypass / TTL 采样。默认 TTL=60s+抖动0–10s，空哨兵15s。"),
        "scenarios": {}, "variants": {}, "emptySentinel": {}, "bypass": {},
    }

    # ---------- 1. 冷/热缓存对照 ----------
    for name, spec in SCENARIOS.items():
        print(f"\n=== {name} · {spec['title']} ===", flush=True)
        docker.flushdb()
        token = login(base, "demo_ops_admin")
        payload = payload_for(spec, "placeholder")

        before = read_counters(base)
        cold = run_load(base, token, payload, args.concurrency, args.requests, run_id, f"cold-{name}")
        after_cold = read_counters(base)
        cold_delta = delta(before, after_cold)

        before = read_counters(base)
        warm = run_load(base, token, payload, args.concurrency, args.requests, run_id, f"warm-{name}")
        after_warm = read_counters(base)
        warm_delta = delta(before, after_warm)

        keys = docker.keys()
        ttls = [docker.ttl(k) for k in keys[:5]]
        cacheable = bool(spec.get("cacheable"))
        report["scenarios"][name] = {
            "title": spec["title"], "payload": payload,
            "cacheable": cacheable,
            "cold": {"load": cold, "metricsDelta": cold_delta},
            "warm": {"load": warm, "metricsDelta": warm_delta},
            "cacheKeysAfterWarm": len(keys), "sampleTtlsSeconds": ttls,
        }
        if not cacheable:
            # 便宜查询：冷/热都应 bypass，命中 0、无 key、每次真实执行；不得被静默缓存。
            for phase, load, dm in (("cold", cold, cold_delta), ("warm", warm, warm_delta)):
                if dm.get("hitDelta", 0) != 0 or dm.get("sqlExecuteDelta", 0) != load["requests"]:
                    report.setdefault("policyViolations", []).append(
                        f"{name}:{phase} hitΔ={dm.get('hitDelta')} execΔ={dm.get('sqlExecuteDelta')} "
                        f"requests={load['requests']}"
                    )
            print(f"  [bypass] cold: ok={cold['successes']}/{cold['requests']} p50={cold['p50Ms']}ms "
                  f"hitΔ={cold_delta.get('hitDelta')} bypassΔ={cold_delta.get('bypassDelta')} "
                  f"execΔ={cold_delta.get('sqlExecuteDelta')} loadΔ={cold_delta.get('loadDelta')}", flush=True)
            print(f"  [bypass] warm: ok={warm['successes']}/{warm['requests']} p50={warm['p50Ms']}ms "
                  f"hitΔ={warm_delta.get('hitDelta')} bypassΔ={warm_delta.get('bypassDelta')} "
                  f"execΔ={warm_delta.get('sqlExecuteDelta')} keys={len(keys)}", flush=True)
            continue
        print(f"  cold: ok={cold['successes']}/{cold['requests']} p50={cold['p50Ms']}ms "
              f"hitΔ={cold_delta.get('hitDelta')} missΔ={cold_delta.get('missDelta')} "
              f"loadΔ={cold_delta.get('loadDelta')} claimΔ={cold_delta.get('claimDelta')} "
              f"waitΔ={cold_delta.get('waitDelta')} execΔ={cold_delta.get('sqlExecuteDelta')}", flush=True)
        print(f"  warm: ok={warm['successes']}/{warm['requests']} p50={warm['p50Ms']}ms "
              f"hitΔ={warm_delta.get('hitDelta')} missΔ={warm_delta.get('missDelta')} "
              f"execΔ={warm_delta.get('sqlExecuteDelta')} auditΔ={warm_delta.get('auditWriteDelta')} "
              f"ttl={ttls}", flush=True)

    # ---------- 2. 变体不误命中（缓存可达重查询为基准；不能用被 bypass 的 KPI） ----------
    print("\n=== variants: 不同 timeRange / filter / limit / groupBy 不误命中 ===", flush=True)
    base_spec = VARIANT_BASE
    base_payload = payload_for(base_spec, "placeholder")
    docker.flushdb()
    token = login(base, "demo_ops_admin")
    # 预热基础 key
    ok_rows = query_once(base, token, base_payload, f"m4-var-{run_id}-base")
    assert ok_rows[1], ok_rows
    variant_defs = {
        "timeRange": dict(base_payload, timeRange={"start": "2026-08-31", "end": "2026-09-30"}),
        "filter": dict(base_payload, filters=[{"field": "industry", "op": "EQ", "value": "金融"}]),
        "limit": dict(base_payload, limit=50),
        "groupBy": dict(base_payload, groupBy=["region", "industry"]),
    }
    for vname, vpayload in variant_defs.items():
        before = read_counters(base)
        _, ok1, _, rows1 = query_once(base, token, vpayload, f"m4-var-{run_id}-{vname}-1")
        mid = read_counters(base)
        _, ok2, _, rows2 = query_once(base, token, vpayload, f"m4-var-{run_id}-{vname}-2")
        after = read_counters(base)
        d1, d2 = delta(before, mid), delta(mid, after)
        report["variants"][vname] = {
            "first": {"ok": ok1, "rows": len(rows1), "delta": d1},
            "second": {"ok": ok2, "rows": len(rows2), "delta": d2},
        }
        print(f"  {vname:10} first: missΔ={d1.get('missDelta')} loadΔ={d1.get('loadDelta')} "
              f"execΔ={d1.get('sqlExecuteDelta')} | second: hitΔ={d2.get('hitDelta')} "
              f"execΔ={d2.get('sqlExecuteDelta')}", flush=True)

    # ---------- 3. 空结果哨兵（仍须是缓存可达重查询；v2 估算 cost≈97.9k 且返回 0 行） ----------
    print("\n=== empty sentinel ===", flush=True)
    empty_payload = dict(base_payload, filters=[{"field": "region", "op": "EQ", "value": "__no_such_region__"}])
    before = read_counters(base)
    _, ok1, _, rows1 = query_once(base, token, empty_payload, f"m4-empty-{run_id}-1")
    mid = read_counters(base)
    _, ok2, _, rows2 = query_once(base, token, empty_payload, f"m4-empty-{run_id}-2")
    after = read_counters(base)
    d1, d2 = delta(before, mid), delta(mid, after)
    empty_ttls = [docker.ttl(k) for k in docker.keys() if docker.ttl(k) <= 20]
    report["emptySentinel"] = {
        "first": {"ok": ok1, "rows": len(rows1), "delta": d1},
        "second": {"ok": ok2, "rows": len(rows2), "delta": d2},
        "emptyTtlsSeconds": empty_ttls[:5],
    }
    print(f"  first: ok={ok1} rows={len(rows1)} missΔ={d1.get('missDelta')} execΔ={d1.get('sqlExecuteDelta')}")
    print(f"  second: ok={ok2} rows={len(rows2)} hitΔ={d2.get('hitDelta')} "
          f"emptyHitΔ={d2.get('emptyHitDelta')} execΔ={d2.get('sqlExecuteDelta')} emptyTtl={empty_ttls[:5]}")

    # ---------- 4. bypass：非白名单指标 / 带数据范围的角色 ----------
    print("\n=== bypass ===", flush=True)
    before = read_counters(base)
    unlisted = {"metricId": "ticket_sla_breach_rate", "groupBy": ["region"], "filters": [],
                "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": 100}
    r1 = query_once(base, token, unlisted, f"m4-bypass-metric-{run_id}-1")
    r2 = query_once(base, token, unlisted, f"m4-bypass-metric-{run_id}-2")
    mid = read_counters(base)
    byp_metric = delta(before, mid)
    ent_token = login(base, "demo_enterprise_admin")
    # 带数据范围角色必须 bypass：用同一重查询 payload，排除“便宜查询本来就被成本准入 bypass”的混淆。
    scoped_payload = dict(base_payload)
    rs1 = query_once(base, ent_token, scoped_payload, f"m4-bypass-role-{run_id}-1")
    rs2 = query_once(base, ent_token, scoped_payload, f"m4-bypass-role-{run_id}-2")
    after = read_counters(base)
    byp_role = delta(mid, after)
    report["bypass"] = {
        "unlistedMetric": {"metric": "ticket_sla_breach_rate", "ok": [r1[1], r2[1]],
                           "rows": [len(r1[3]), len(r2[3])], "delta": byp_metric},
        "scopedRole": {"user": "demo_enterprise_admin", "ok": [rs1[1], rs2[1]],
                       "rows": [len(rs1[3]), len(rs2[3])], "delta": byp_role},
    }
    print(f"  unlisted metric: ok={r1[1]}/{r2[1]} bypassΔ={byp_metric.get('bypassDelta')} "
          f"hitΔ={byp_metric.get('hitDelta')} execΔ={byp_metric.get('sqlExecuteDelta')}")
    print(f"  scoped role: ok={rs1[1]}/{rs2[1]} rows={len(rs1[3])}/{len(rs2[3])} "
          f"bypassΔ={byp_role.get('bypassDelta')} hitΔ={byp_role.get('hitDelta')} "
          f"execΔ={byp_role.get('sqlExecuteDelta')}")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\nwritten: {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
