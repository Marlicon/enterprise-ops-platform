"""M7 v2 压测汇总：把 sentinelops_data_v2 冻结数据上四组证据合并成一份可复算摘要。

组 1 基线（M2，无索引/无结果缓存，app 每场景重启）：v2_m2_baseline_*.json
组 2 MySQL 读路径（M3，同 app 热机 before_warm → 加索引 → after_warm）：v2_m3_readpath_*_warm_*.json
组 3 结果缓存（M4，cache-off 对照 vs cache-on 热/冷）：v2_m4_cache_off_control / v2_m4_cache_bench
组 4 过载（M5，隔离度收紧 30 重查询 + 探针）：v2_m5_overload_*.json

用法：python -X utf8 tools/m7_pressure_summary.py --output Plan/evidence/v2_m7_pressure_summary_20261222.json
"""
from __future__ import annotations

import argparse
import json
import os
import platform
import socket
import subprocess
import sys
from datetime import datetime
from pathlib import Path

PROJECT_ONE = Path(__file__).resolve().parents[1]
EVIDENCE = PROJECT_ONE / "Plan" / "evidence"

DATASET_COUNTS = {
    "enterprise_customer": 144, "sales_order": 4173, "service_contract": 3021, "service_ticket": 13209,
    "agent_metric_definition": 10, "agent_runtime_anomaly": 260, "contract_document": 24,
    "agent_metric_daily": 1929692, "ticket_satisfaction": 4383, "contract_clause": 5151,
}


def load(name: str) -> dict:
    return json.loads((EVIDENCE / name).read_text(encoding="utf-8"))


def delta_pct(before: float, after: float) -> float:
    return round((after - before) / before * 100, 1) if before else 0.0


def machine_info() -> dict:
    info = {
        "node": socket.gethostname(),
        "platform": platform.platform(),
        "python": platform.python_version(),
        "cpuCount": os.cpu_count(),
    }
    try:
        ps = ("$c=Get-CimInstance Win32_Processor | Select-Object -First 1; "
              "$s=Get-CimInstance Win32_ComputerSystem; "
              "[pscustomobject]@{cpu=$c.Name.Trim(); cores=$c.NumberOfCores; logical=$c.NumberOfLogicalProcessors; "
              "ramGB=[math]::Round($s.TotalPhysicalMemory/1GB,1)} | ConvertTo-Json -Compress")
        proc = subprocess.run(["powershell", "-NoProfile", "-Command", ps], capture_output=True,
                              text=True, timeout=30)
        if proc.returncode == 0 and proc.stdout.strip():
            info.update(json.loads(proc.stdout.strip()))
    except Exception:
        pass
    for key, cmd in {
        "dockerServer": ["docker", "version", "--format", "{{.Server.Version}}"],
        "mysql": ["docker", "exec", "-e", "MYSQL_PWD=change-me-root", "enterprise-ops-platform-mysql-1",
                  "mysql", "-uroot", "-N", "-e", "SELECT VERSION()"],
        "redis": ["docker", "exec", "enterprise-ops-platform-redis-1", "redis-cli", "INFO", "server"],
    }.items():
        try:
            out = subprocess.run(cmd, capture_output=True, text=True, timeout=30).stdout.strip()
            if key == "redis":
                out = next((line.split(":", 1)[1].strip() for line in out.splitlines()
                            if line.startswith("redis_version:")), "")
            if out:
                info[key] = out
        except Exception:
            pass
    return info


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()

    m2 = load("v2_m2_baseline_20261222.json")
    m3_before = load("v2_m3_readpath_before_warm_20261222.json")
    m3_after = load("v2_m3_readpath_after_warm_20261222.json")
    m4_bench = load("v2_m4_cache_bench_20261222.json")
    m4_control = load("v2_m4_cache_off_control_20261222.json")
    m5 = load("v2_m5_overload_20261222.json")
    m6_path = EVIDENCE / "m6_sqlquery_contract_v2_20261221.json"
    m6 = json.loads(m6_path.read_text(encoding="utf-8")) if m6_path.exists() else {}

    summary: dict = {
        "name": "m7_pressure_summary",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "machine": machine_info(),
        "dataset": {
            "datasetVersion": "sentinelops_data_v2",
            "asOfDate": "2026-09-30",
            "manifestSha256": "f0a9740c17eea3e3bd86156bc51b6564de89432d4b52898c1dd0946954840ec4",
            "perfDataVolume": "D:/query-gateway/docker-data-v2-perf/mysql-v4",
            **DATASET_COUNTS,
        },
        "config": {
            "benchEnv": {"QUERY_MAX_REQUESTS_PER_MINUTE": 100000, "DB_POOL_MAX_SIZE": 50,
                         "QUERY_POOL_SIZE": 32, "QUERY_MAX_CONCURRENT": 24,
                         "QUERY_QUEUE_CAPACITY": 64, "QUERY_QUEUE_TIMEOUT_MS": 3000,
                         "QUERY_MAX_QUERY_COST": 200000, "QUERY_MAX_SCAN_ROWS": 500000,
                         "QUERY_RESULT_CACHE_ENABLED": "false(M2/M3) / true(M4)"},
            "m5OverloadEnv": m5.get("env"),
            "note": "v2 数据量/估算成本显著高于 v1：M2/M3/M4 压测 env 使用限流 100000/池 50/查询池 32/舱壁 24/队列 64/cost 200000/scan 500000，"
                    "M2/M3 显式 cache-off；M5 单独收紧池 2/舱壁 12/队列 8/排队超时 1000ms，并放宽 cost 1000000/scan 1200000 让全窗口 backlog 重查询真实执行；"
        "首轮（Plan/15）脚本结束恢复的是当时默认 env（限流 60、cost 20000、scan 100000、缓存开）；"
        "2026-12-22 后续优化（Plan/16）已把默认校准为 cost 120000/scan 400000，并加入缓存成本准入/预 bypass；"
        "复现首轮数字需按 Plan/15 显式 env，当前默认口径看 Plan/16。",
        },
        "evidence": {
            "M2_baseline": {"file": "v2_m2_baseline_20261222.json",
                            "runId": m2.get("runId"), "gitCommit": m2.get("gitCommit"),
                            "generatedAt": m2.get("generatedAt")},
            "M3_before_warm": {"file": "v2_m3_readpath_before_warm_20261222.json", "runId": m3_before.get("runId")},
            "M3_after_warm": {"file": "v2_m3_readpath_after_warm_20261222.json", "runId": m3_after.get("runId")},
            "M4_cache_bench": {"file": "v2_m4_cache_bench_20261222.json", "runId": m4_bench.get("runId")},
            "M4_cache_off_control": {"file": "v2_m4_cache_off_control_20261222.json", "runId": m4_control.get("runId")},
            "M5_overload": {"file": "v2_m5_overload_20261222.json", "gitCommit": m5.get("gitCommit")},
            "M6_sqlquery_contract_reference": {"file": "m6_sqlquery_contract_v2_20261221.json",
                                               "runId": m6.get("runId"), "allPassed": m6.get("allPassed")},
        },
        "reproduce": {
            "M2": "v2 压测 env（cache off）下 python tools/run_m2_baseline.py --output Plan/evidence/v2_m2_baseline_20261222.json",
            "M3": "before_warm → mysql < sql/migration-m3-readpath-indexes.sql → after_warm（见 Plan/15）",
            "M4": "cache-off 对照 python tools/run_m3_readpath_bench.py --label cache_off_warm；cache-on python tools/run_m4_cache_bench.py（见 Plan/15）",
            "M5": "清空压测 env（只保留 QUERY_GATEWAY_DOCKER_DATA）后 python tools/m5_overload_check.py；结束自动恢复默认 env（见 Plan/15）",
            "M6": "既有 v2 契约参考 evidence/m6_sqlquery_contract_v2_20261221.json（本轮未重跑 M6）",
        },
    }

    # ---------- 组 1：M2 基线（无索引、无结果缓存） ----------
    baseline = {}
    for scene, data in m2["scenarios"].items():
        w = data["warmLoad"]
        baseline[scene] = {
            "title": data.get("title"), "coldFirstLatencyMs": data["cold"].get("firstLatencyMs"),
            "p50Ms": w["p50Ms"], "p95Ms": w["p95Ms"], "p99Ms": w["p99Ms"],
            "throughputPerSecond": w["throughputPerSecond"], "successes": w["successes"],
            "requests": w["requests"], "errorRate": w.get("errorRate", 0),
        }
    summary["group1_baseline"] = baseline

    # ---------- 组 2：M3 索引前后（同 app 热机） ----------
    m3rows = {}
    for scene, before in m3_before["scenarios"].items():
        after = m3_after["scenarios"].get(scene, {})
        bw, aw = before["warmLoad"], after.get("warmLoad", {})
        if bw.get("successes", 0) == 0 or aw.get("successes", 0) == 0:
            m3rows[scene] = {"title": before.get("title"), "skipped": "被默认成本闸门拒绝（200/200 均未执行）",
                             "beforeSuccesses": bw.get("successes"), "afterSuccesses": aw.get("successes")}
            continue
        m3rows[scene] = {
            "title": before.get("title"),
            "before": {"p50Ms": bw["p50Ms"], "p95Ms": bw["p95Ms"], "p99Ms": bw["p99Ms"],
                       "throughputPerSecond": bw["throughputPerSecond"], "successes": bw["successes"]},
            "after": {"p50Ms": aw["p50Ms"], "p95Ms": aw["p95Ms"], "p99Ms": aw["p99Ms"],
                      "throughputPerSecond": aw["throughputPerSecond"], "successes": aw["successes"]},
            "p50DeltaPct": delta_pct(bw["p50Ms"], aw["p50Ms"]),
            "p95DeltaPct": delta_pct(bw["p95Ms"], aw["p95Ms"]),
            "throughputDeltaPct": delta_pct(bw["throughputPerSecond"], aw["throughputPerSecond"]),
            "sameResultHash": before.get("sampleResultHash") == after.get("sampleResultHash")
                              and before.get("sampleTotal") == after.get("sampleTotal"),
        }
    summary["group2_mysql_index"] = m3rows

    # ---------- 组 3：M4 结果缓存（无缓存对照 vs 有缓存；冷/热） ----------
    m4rows = {}
    for scene, on in m4_bench["scenarios"].items():
        off = m4_control["scenarios"].get(scene, {})
        ow = off.get("warmLoad", {})
        warm = on["warm"]["load"]
        cold = on["cold"]["load"]
        m4rows[scene] = {
            "title": on.get("title"),
            "cacheOffWarm": {"p50Ms": ow.get("p50Ms"), "p95Ms": ow.get("p95Ms"), "p99Ms": ow.get("p99Ms"),
                             "throughputPerSecond": ow.get("throughputPerSecond")},
            "cacheOnWarm": {"p50Ms": warm["p50Ms"], "p95Ms": warm["p95Ms"], "p99Ms": warm["p99Ms"],
                            "throughputPerSecond": warm["throughputPerSecond"]},
            "cacheOnCold": {"p50Ms": cold["p50Ms"], "p95Ms": cold["p95Ms"], "p99Ms": cold["p99Ms"],
                            "throughputPerSecond": cold["throughputPerSecond"],
                            "metricsDelta": on["cold"]["metricsDelta"]},
            "warmMetricsDelta": on["warm"]["metricsDelta"],
            "p50DeltaPctVsNoCache": delta_pct(ow["p50Ms"], warm["p50Ms"]) if ow else None,
            "throughputDeltaPctVsNoCache": delta_pct(ow["throughputPerSecond"], warm["throughputPerSecond"]) if ow else None,
        }
    summary["group3_result_cache"] = m4rows

    # ---------- 组 4：M5 过载 ----------
    burst = m5["burst"]
    summary["group4_overload"] = {
        "env": m5.get("env"),
        "method": "30 个不同 limit 的全窗口 ticket_backlog_count 重查询（cache miss，v2 ~2.2s/条）同时到达；"
                  "隔离：池 2 / 舱壁 12 / 队列 8 / 排队超时 1000ms。",
        "codes": burst.get("codes"), "classCounts": burst.get("classCounts"),
        "latencyMs": burst.get("latencyMs"), "elapsedSeconds": burst.get("elapsedSeconds"),
        "fastRejectLatenciesMs": burst.get("fastRejectLatenciesMs"),
        "metricsDelta": burst.get("metricsDelta"),
        "probesDuringOverload": m5["probesDuringOverload"]["probes"],
        "probeCountersDelta": m5["probesDuringOverload"]["countersDeltaDuringProbes"],
        "probeWindowSeconds": m5["probesDuringOverload"]["probeWindowSeconds"],
        "afterBurst": m5.get("afterBurst"),
        "sqlTimeout": {k: v for k, v in m5.get("sqlTimeout", {}).items()
                       if k in ("codes", "latenciesMs", "executionTimeoutCounter")},
    }

    out = args.output
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"written {out}")
    print("machine:", json.dumps(summary["machine"], ensure_ascii=False))
    print("M3 scenarios compared:", [k for k, v in m3rows.items() if "before" in v])
    print("M4 scenarios:", list(m4rows))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
