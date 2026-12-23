"""运行异常自动检测端到端验证（2026-12-21，M8）。

验证“原始数据改动 -> 不需要手动重跑扫描脚本 -> 下一自动周期重算并替换冻结快照”：

1. OPS 登录，读 GET /api/v1/agent/runtime-anomalies（最新冻结快照）与 /status（周期/状态）；
2. 从当前快照里挑一条 ticket_count 异常（带 region 范围，例如 华中）；
   直接往原始 service_ticket 表插入 10 张该区域、落在该异常观察窗口内的临时工单
   （ticket_no 前缀 RTCHK-<run>-，插入的 created_at 落在窗口内）；
3. 不调用任何扫描脚本、不点“立即检测”，只等 20 秒自动周期：轮询 /status 直到 latestRunId 变化，
   再读列表断言出现同范围且 observed_value 明显上升的 ticket_count 案例（原始数据改动被自动检测到）；
4. 无论断言成败，finally 删除临时工单；再等下一自动周期，断言快照回到插入前的基线签名
   （case_id + 指标 + 范围 + 窗口 + observed/baseline/deviation 全部一致，只有 detected_at 变为新时间）。

用法：
  python tools/runtime-anomaly-auto-check.py
  python tools/runtime-anomaly-auto-check.py --output Plan/evidence/m8_runtime_anomaly_auto_check_20261221.json

可选环境变量：MYSQL_CONTAINER（默认 enterprise-ops-platform-mysql-1）、MYSQL_ROOT_PASSWORD（默认 change-me-root）。
"""
from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import date, timedelta

BASE = "http://localhost:8080"
PASSWORD = "demo-only"
CONTAINER = os.environ.get("MYSQL_CONTAINER", "enterprise-ops-platform-mysql-1")
ROOT_PASSWORD = os.environ.get("MYSQL_ROOT_PASSWORD", "change-me-root")
WAIT_SECONDS = 70
POLL_SECONDS = 2
INSERT_COUNT = 10


def http(method: str, path: str, payload=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = token
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=25) as resp:
            return json.load(resp)
    except urllib.error.HTTPError as exc:
        return json.load(exc)


def login() -> str:
    body = http("POST", "/api/v1/auth/login", {"username": "demo_ops_admin", "password": PASSWORD})
    if body.get("code") != 0:
        raise SystemExit(f"OPS 登录失败：{body}")
    return body["data"]["token"]


def mysql(sql: str, db: str = "business_db") -> str:
    proc = subprocess.run(
        ["docker", "exec", "-i", "-e", f"MYSQL_PWD={ROOT_PASSWORD}", CONTAINER,
         "mysql", "-uroot", "-N", "--batch", "--raw", "--default-character-set=utf8mb4", db],
        input=sql.encode("utf-8"), capture_output=True,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"mysql failed: {proc.stderr.decode('utf-8', 'replace')[:500]}")
    return proc.stdout.decode("utf-8", "replace")


def get_list(token):
    body = http("GET", "/api/v1/agent/runtime-anomalies", token=token)
    if body.get("code") != 0:
        raise AssertionError(f"list failed: {body}")
    return body["data"]


def get_status(token):
    body = http("GET", "/api/v1/agent/runtime-anomalies/status", token=token)
    if body.get("code") != 0:
        raise AssertionError(f"status failed: {body}")
    return body["data"]


def signature(rows):
    """忽略 detected_at（每次检测都会变），比较冻结内容的稳定签名。"""
    items = []
    for row in rows:
        items.append((
            row["case_id"], row["metric_id"],
            json.dumps(row.get("scope") or {}, ensure_ascii=False, sort_keys=True),
            str(row["window_start"])[:10], str(row["window_end"])[:10],
            round(float(row["observed_value"]), 4), round(float(row["baseline_value"]), 4),
            round(float(row["deviation_ratio"]), 4),
        ))
    return sorted(items)


def wait_run(token, previous_run_id: str, timeout: int = WAIT_SECONDS):
    """不调用扫描 / refresh，只轮询状态，等自动周期产生新的 run。"""
    started = time.time()
    last = None
    while time.time() - started < timeout:
        last = get_status(token)
        run_id = last.get("latestRunId")
        if run_id and run_id != previous_run_id and last.get("lastStatus") == "SUCCESS":
            return last, round(time.time() - started, 1)
        time.sleep(POLL_SECONDS)
    raise AssertionError(f"等待自动检测超时（{timeout}s），最后状态：{last}")


def main() -> int:
    global BASE
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--output", default="")
    args = parser.parse_args()
    BASE = args.base_url.rstrip("/")

    evidence = {"startedAt": time.strftime("%Y-%m-%dT%H:%M:%S"), "baseUrl": BASE, "inserted": 0}
    token = login()
    before_status = get_status(token)
    before_rows = get_list(token)
    before_sig = signature(before_rows)
    run_id = before_status.get("latestRunId")
    if not run_id:
        raise AssertionError(f"自动检测尚未产生快照：{before_status}")
    if before_status.get("enabled") is not True:
        raise AssertionError(f"自动检测未开启：{before_status}")
    if not before_rows:
        raise AssertionError("最新快照为空，无法验证")

    target = next((row for row in before_rows
                   if row["metric_id"] == "ticket_count" and "region" in (row.get("scope") or {})), None)
    if target is None:
        raise AssertionError("当前快照里没有带 region 的 ticket_count 案例")
    scope = target["scope"]
    region = scope["region"]
    ws = date.fromisoformat(str(target["window_start"])[:10])
    we = date.fromisoformat(str(target["window_end"])[:10])
    total_days = (we - ws).days + 1
    old_observed = float(target["observed_value"])
    evidence.update({
        "before": {"runId": run_id, "cases": len(before_rows), "status": before_status,
                   "detectedAt": before_rows[0].get("detected_at")},
        "target": {"caseId": target["case_id"], "scope": scope, "window": [ws.isoformat(), we.isoformat()],
                   "observedValue": old_observed, "baselineValue": target["baseline_value"],
                   "deviationRatio": target["deviation_ratio"]},
    })
    print(f"[1] 基线：runId={run_id} cases={len(before_rows)}；目标 {target['case_id']} "
          f"scope={scope} window={ws}~{we} observed={old_observed}")

    prefix = f"RTCHK-{uuid.uuid4().hex[:8]}"
    created_by = mysql("SELECT id FROM user_account ORDER BY id LIMIT 1;").strip().splitlines()[0]
    enterprise_id = mysql(
        f"SELECT id FROM enterprise_customer WHERE region='{region}' ORDER BY id LIMIT 1;"
    ).strip().splitlines()[0]
    category = scope.get("category") or "CLOUD"
    priority = scope.get("priority") or "NORMAL"
    rows_sql = []
    for i in range(INSERT_COUNT):
        day = ws + timedelta(days=i % total_days)
        created = f"{day.isoformat()} 10:00:00"
        deadline = f"{day.isoformat()} 12:00:00"
        ticket_no = f"{prefix}-{i:02d}"
        rows_sql.append(
            f"('{ticket_no}', {enterprise_id}, {created_by}, NULL, '{category}', '{priority}', "
            f"'自动检测验证工单 {i}', 'runtime anomaly auto-check temporary row', 'OPEN', 0, "
            f"'{deadline}', NULL, '{created}', '{created}')"
        )
    insert_sql = (
        "INSERT INTO service_ticket (ticket_no, enterprise_id, created_by, assignee_id, category, priority, "
        "title, description, status, version, sla_deadline, resolved_at, created_at, updated_at) VALUES\n"
        + ",\n".join(rows_sql) + ";"
    )
    cleaned = False
    try:
        mysql(insert_sql)
        evidence["inserted"] = INSERT_COUNT
        evidence["injection"] = {"prefix": prefix, "enterpriseId": enterprise_id, "category": category,
                                 "priority": priority, "createdBy": created_by}
        print(f"[2] 已直接改原始表：插入 {INSERT_COUNT} 张 {region}/{category} 工单（前缀 {prefix}），"
              f"不调用任何扫描脚本，等 20 秒自动周期…")

        after_status, waited = wait_run(token, run_id)
        after_rows = get_list(token)
        after_sig = signature(after_rows)
        evidence["afterInsert"] = {"runId": after_status["latestRunId"], "cases": len(after_rows),
                                   "waitedSeconds": waited, "status": after_status}
        print(f"[3] 自动检测完成：新 runId={after_status['latestRunId']}，等待 {waited}s，"
              f"cases={len(after_rows)}，lastStatus={after_status['lastStatus']}")

        assert after_sig != before_sig, "原始表已变，但自动检测快照内容没有变化"
        target_key = json.dumps(scope, ensure_ascii=False, sort_keys=True)
        grown = []
        for row in after_rows:
            if row["metric_id"] != "ticket_count":
                continue
            if json.dumps(row.get("scope") or {}, ensure_ascii=False, sort_keys=True) != target_key:
                continue
            if float(row["observed_value"]) > old_observed:
                grown.append(row)
        assert grown, f"自动检测快照里没有找到 {scope} 的 ticket_count 案例 observed 上升"
        grown.sort(key=lambda row: float(row["observed_value"]), reverse=True)
        top = grown[0]
        assert float(top["observed_value"]) >= old_observed + 1, "observed 没有明显上升"
        evidence["automaticDetection"] = {
            "grew": [{"caseId": row["case_id"], "observedValue": row["observed_value"],
                      "baselineValue": row["baseline_value"], "deviationRatio": row["deviation_ratio"],
                      "window": [str(row["window_start"])[:10], str(row["window_end"])[:10]]} for row in grown[:5]],
            "snapshotChanged": True,
        }
        print(f"[4] 验证通过：原始数据改动后自动出现 {target['case_id']} 同范围新案例 "
              f"observed={top['observed_value']}（原 {old_observed}），未调用扫描脚本/未点立即检测")
    finally:
        deleted = mysql(f"DELETE FROM service_ticket WHERE ticket_no LIKE '{prefix}-%';")
        left = mysql(f"SELECT COUNT(*) FROM service_ticket WHERE ticket_no LIKE '{prefix}-%';").strip()
        cleaned = True
        evidence["cleanup"] = {"deletedPrefix": prefix, "left": int(left or 0)}
        print(f"[5] 已清理临时工单（残留 {left} 行）；等下一个自动周期恢复基线…")

    try:
        restored_status, restored_waited = wait_run(token, after_status["latestRunId"])
        restored_rows = get_list(token)
        restored_sig = signature(restored_rows)
        evidence["afterCleanup"] = {"runId": restored_status["latestRunId"], "cases": len(restored_rows),
                                    "waitedSeconds": restored_waited, "restoredToBaseline": restored_sig == before_sig}
        print(f"[6] 恢复自动检测完成：runId={restored_status['latestRunId']}，等待 {restored_waited}s，"
              f"cases={len(restored_rows)}，与基线签名一致={restored_sig == before_sig}")
        assert restored_sig == before_sig, "清理临时数据后，自动检测快照没有恢复到基线内容"
    except Exception as exc:  # 清理后的恢复失败也要明确报错，提示数据已清理但快照未恢复
        evidence["afterCleanupError"] = str(exc)
        evidence["ok"] = False
        print(f"恢复基线失败：{exc}")
        _write(args.output, evidence)
        return 1

    evidence["ok"] = True
    evidence["finishedAt"] = time.strftime("%Y-%m-%dT%H:%M:%S")
    _write(args.output, evidence)
    print("\nPASS：原始数据改动 -> 自动周期检测 -> 新快照生效 -> 清理后自动恢复基线，全程未手动触发扫描。")
    return 0


def _write(path: str, evidence: dict) -> None:
    if path:
        with open(path, "w", encoding="utf-8") as fh:
            json.dump(evidence, fh, ensure_ascii=False, indent=2)
        print(f"evidence -> {path}")


if __name__ == "__main__":
    sys.exit(main())
