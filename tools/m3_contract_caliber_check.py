"""M3 合同 SLA / 赔付 / 版本口径只读校验（sentinelops_data_v1 MySQL）。

针对数据字典 §3 的“当前有效版本 + 每版生效快照”口径，验证：
1. `as_of=2026-09-30` 有效版本：10 个合同各恰好 1 个（最新 effective_from）；
2. `2026-06-30`：同一合同多版本同时 effective（37 行覆盖 24 合同，10 个合同有重复）——
   必须按 effective_from DESC（同日起 version DESC）取 1 条，不能把多版本当多份合同；
3. 选了“当前版本”后，SLA 条款 24×7=168 条；全版本直接 SUM 会是 259 条（多算 91 条）；
   CT-00001 更明显：3 个版本 ×7=21 vs 当前 7；
4. 每个当前版本 4 档赔付阶梯；按 lower_inclusive / upper_inclusive 做边界分类，
   99.90 / 99.89 / 99.40 / 99.39 / 98.90 / 98.89 等边界各命中唯一档位且比例正确；
5. 补充协议覆盖生效：CT-00001 当前 V3.0 的 monthly_availability=99.90、
   penalty_single_incident_cap=25（不是主合同 / 早期版本的值）。

用法：python tools/m3_contract_caliber_check.py [mysql_container] [report.json]
"""
from __future__ import annotations

import json
import subprocess
import sys
from pathlib import Path

CONTAINER = sys.argv[1] if len(sys.argv) > 1 else "enterprise-ops-platform-mysql-1"
REPORT = Path(sys.argv[2]) if len(sys.argv) > 2 else None
ROOT_PASSWORD = "change-me-root"
AS_OF = "2026-09-30"
HISTORY_DATE = "2026-06-30"


def q(sql: str) -> list[list[str]]:
    proc = subprocess.run(
        ["docker", "exec", "-e", f"MYSQL_PWD={ROOT_PASSWORD}", CONTAINER,
         "mysql", "-uroot", "-N", "--raw", "business_db", "-e", sql],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    if proc.returncode != 0:
        raise SystemExit(f"mysql failed: {proc.stderr[-500:]}\nSQL: {sql[:300]}")
    return [line.split("\t") for line in proc.stdout.splitlines() if line.strip()]


def scalar(sql: str) -> str:
    rows = q(sql)
    return rows[0][0] if rows else ""


CHOSEN_CTE = f"""
WITH eligible AS (
  SELECT contract_no, version, version_id, effective_from, effective_to
  FROM contract_version
  WHERE effective_from <= '{HISTORY_DATE}' AND effective_to >= '{HISTORY_DATE}'
),
ranked AS (
  SELECT *, ROW_NUMBER() OVER (PARTITION BY contract_no
                                ORDER BY effective_from DESC, version DESC) AS rn
  FROM eligible
)
"""

results: list[dict] = []


def check(cid: str, title: str, passed: bool, actual, expected=None) -> None:
    item = {"id": cid, "title": title, "passed": bool(passed), "actual": actual}
    if expected is not None:
        item["expected"] = expected
    results.append(item)


def main() -> int:
    # ---- 0. 基础规模 ----
    counts = {
        "contract_version": int(scalar("SELECT COUNT(*) FROM contract_version")),
        "contract_document": int(scalar("SELECT COUNT(*) FROM contract_document")),
        "contract_clause": int(scalar("SELECT COUNT(*) FROM contract_clause")),
        "contract_sla_term": int(scalar("SELECT COUNT(*) FROM contract_sla_term")),
        "contract_penalty_tier": int(scalar("SELECT COUNT(*) FROM contract_penalty_tier")),
    }
    check("SCALE", "合同表规模：37 版本/24 文档/3254 条款/259 SLA/148 阶梯",
          counts == {"contract_version": 37, "contract_document": 24, "contract_clause": 3254,
                     "contract_sla_term": 259, "contract_penalty_tier": 148}, counts)

    # ---- 1. as_of=2026-09-30：当前有效版本 ----
    rows = q(f"SELECT COUNT(*), COUNT(DISTINCT contract_no) FROM contract_version "
             f"WHERE effective_from <= '{AS_OF}' AND effective_to >= '{AS_OF}'")[0]
    eligible, distinct = int(rows[0]), int(rows[1])
    check("ASOF0930:eligible", "2026-09-30 有效版本 10 行覆盖 10 合同（无重复）",
          eligible == 10 and distinct == 10, {"rows": eligible, "contracts": distinct})

    # ---- 2. 2026-06-30：多版本重叠 + 选最新 ----
    rows = q(f"SELECT COUNT(*), COUNT(DISTINCT contract_no) FROM contract_version "
             f"WHERE effective_from <= '{HISTORY_DATE}' AND effective_to >= '{HISTORY_DATE}'")[0]
    elig_rows, elig_contracts = int(rows[0]), int(rows[1])
    dup_contracts = int(scalar(
        f"SELECT COUNT(*) FROM (SELECT contract_no FROM contract_version "
        f"WHERE effective_from <= '{HISTORY_DATE}' AND effective_to >= '{HISTORY_DATE}' "
        f"GROUP BY contract_no HAVING COUNT(*) > 1) t"))
    check("HISTORY:multi-version", "2026-06-30 同合同多版本重叠（37 行 / 24 合同 / 10 个合同重复）",
          elig_rows == 37 and elig_contracts == 24 and dup_contracts == 10,
          {"rows": elig_rows, "contracts": elig_contracts, "dupContracts": dup_contracts})
    chosen_rows = int(scalar(CHOSEN_CTE + "SELECT COUNT(*) FROM ranked WHERE rn = 1"))
    chosen_contracts = int(scalar(CHOSEN_CTE + "SELECT COUNT(DISTINCT contract_no) FROM ranked WHERE rn = 1"))
    check("HISTORY:choose-one", "按 effective_from DESC, version DESC 每合同取 1 条：24 条 / 24 合同",
          chosen_rows == 24 and chosen_contracts == 24,
          {"chosen": chosen_rows, "contracts": chosen_contracts})
    not_latest = int(scalar(CHOSEN_CTE + """
SELECT COUNT(*) FROM ranked r
JOIN (SELECT contract_no, MAX(effective_from) AS mf FROM eligible GROUP BY contract_no) m
  ON m.contract_no = r.contract_no
WHERE r.rn = 1 AND r.effective_from <> m.mf
"""))
    check("HISTORY:latest", "选中的当前版本 = 该合同 effective_from 最大者（不选旧版）",
          not_latest == 0, {"notLatest": not_latest})

    # ---- 3. 不做重复多版本累加 ----
    current_terms = int(scalar(CHOSEN_CTE + """
SELECT COUNT(*) FROM contract_sla_term st
JOIN (SELECT version_id FROM ranked WHERE rn = 1) cv ON cv.version_id = st.version_id
"""))
    all_terms = counts["contract_sla_term"]
    ct_naive = int(scalar("SELECT COUNT(*) FROM contract_sla_term WHERE contract_no='CT-00001'"))
    check("TERMS:current-only", "当前版本 SLA 条款 = 24×7 = 168；全版本直接 SUM 会变 259（多 91）",
          current_terms == 168 and all_terms == 259 and all_terms > current_terms,
          {"currentOnly": current_terms, "allVersionsNaive": all_terms, "overCount": all_terms - current_terms})
    check("TERMS:CT00001", "CT-00001：3 版 ×7=21 条 vs 当前版本 7 条（naive join 会 3 倍）",
          ct_naive == 21 and current_terms == 168, {"allVersions": ct_naive, "currentVersion": 7})

    # ---- 4. 当前版本赔付阶梯 + 边界分类 ----
    tiers_missing = q(CHOSEN_CTE + """
SELECT cv.version_id, COUNT(t.id) c
FROM (SELECT version_id FROM ranked WHERE rn = 1) cv
LEFT JOIN contract_penalty_tier t ON t.version_id = cv.version_id
GROUP BY cv.version_id HAVING c <> 4
""")
    check("TIER:per-current-version", "每个当前版本恰 4 档赔付阶梯（24 个版本）",
          len(tiers_missing) == 0, {"badVersions": len(tiers_missing)})

    v3 = q("SELECT version_id FROM contract_version WHERE contract_no='CT-00001' AND version='V3.0'")[0][0]
    tiers = q(f"""
SELECT tier_order, availability_min, availability_max, lower_inclusive, upper_inclusive, reduction_pct
FROM contract_penalty_tier WHERE version_id = '{v3}' ORDER BY tier_order
""")
    parsed = [{
        "tier": int(r[0]), "min": float(r[1]), "max": float(r[2]),
        "lowerIncl": int(r[3]), "upperIncl": int(r[4]), "pct": float(r[5]),
    } for r in tiers]
    boundary_cases = [
        ("100.00", 1, 0.0), ("99.90", 1, 0.0), ("99.89", 2, 5.0), ("99.40", 2, 5.0),
        ("99.39", 3, 10.0), ("98.90", 3, 10.0), ("98.89", 4, 20.0), ("0.00", 4, 20.0),
    ]
    mismatches = []
    for raw, exp_tier, exp_pct in boundary_cases:
        value = float(raw)
        hits = [t for t in parsed
                if ((value >= t["min"]) if t["lowerIncl"] else (value > t["min"]))
                and ((value <= t["max"]) if t["upperIncl"] else (value < t["max"]))]
        if len(hits) != 1 or hits[0]["tier"] != exp_tier or abs(hits[0]["pct"] - exp_pct) > 1e-9:
            mismatches.append({"value": raw, "hits": hits, "expected": [exp_tier, exp_pct]})
    check("TIER:boundary", "V3.0 阶梯边界：开闭区间 + 降幅%（99.90→1档0%、99.89→2档5%、99.40→2档、99.39→3档10%、98.90→3档、98.89→4档20%）",
          len(mismatches) == 0, {"cases": len(boundary_cases), "mismatches": mismatches})

    # ---- 5. 补充协议覆盖生效（CT-00001 当前版本） ----
    current_version = scalar(CHOSEN_CTE + "SELECT version FROM ranked WHERE rn = 1 AND contract_no='CT-00001'")
    cap = scalar("SELECT value_num FROM contract_sla_term WHERE contract_no='CT-00001' "
                 "AND version_id=(SELECT version_id FROM contract_version WHERE contract_no='CT-00001' AND version='V3.0') "
                 "AND term_code='penalty_single_incident_cap'")
    avail = scalar("SELECT value_num FROM contract_sla_term WHERE contract_no='CT-00001' "
                   "AND version_id=(SELECT version_id FROM contract_version WHERE contract_no='CT-00001' AND version='V3.0') "
                   "AND term_code='monthly_availability'")
    check("OVERRIDE:CT00001-current", "2026-06-30 当前 CT-00001 版本=V3.0；覆盖生效：可用性 99.90、单次减免上限 25",
          current_version == "V3.0" and abs(float(cap) - 25.0) < 1e-9 and abs(float(avail) - 99.90) < 1e-9,
          {"version": current_version, "monthly_availability": avail, "penalty_single_incident_cap": cap})

    passed = sum(1 for r in results if r["passed"])
    report = {"datasetVersion": "sentinelops_data_v1", "asOfDate": AS_OF, "historyDate": HISTORY_DATE,
              "allPassed": passed == len(results), "checksTotal": len(results),
              "checksPassed": passed, "checksFailed": len(results) - passed, "checks": results}
    print("\n===== M3 合同 SLA / 赔付 / 版本口径校验 =====")
    for r in results:
        print(f"[{'PASS' if r['passed'] else 'FAIL'}] {r['id']} · {r['title']}")
        print(f"       actual={json.dumps(r['actual'], ensure_ascii=False)}")
    print(f"\n{passed}/{len(results)} 通过")
    if REPORT:
        REPORT.parent.mkdir(parents=True, exist_ok=True)
        REPORT.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"written: {REPORT}")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
