"""M6 sql-query 接口契约验收（sentinelops_data_v2）。

覆盖《项目二 Text2SQL 只读查询接口边界》§7.1：
身份/角色（401/403、伪造身份无效）→ 白名单/子集（JOIN/WHERE/GROUP/HAVING/ORDER/LIMIT/聚合/DISTINCT/函数；
CTE/UNION/子查询/窗口/注释/多语句/DDL/DML/SELECT * 等全部拒绝）→ 限额（默认100/最大200/钳位/自动补/truncated）→
成本拒绝 → 只读（16 张白名单表 CHECKSUM 前后一致 + 只读账号写被拒）→ 审计（每个请求一行，成功/失败字段齐全）→
回归（既有 /api/v1/queries 正常）。

用法：python -X utf8 tools/m6_sqlquery_check.py --output Plan/evidence/m6_sqlquery_contract_20261218.json
"""
from __future__ import annotations

import argparse
import json
import subprocess
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

BASE = "http://127.0.0.1:8080"
ROOT_PASSWORD = "change-me-root"
READONLY_PASSWORD = "change-me-readonly"
WHITELIST_TABLES = ["enterprise_customer", "product_package", "marketing_campaign", "sales_lead", "sales_order",
                    "service_contract", "service_ticket", "ticket_satisfaction", "user_account", "user_role",
                    "customer_manager_assignment", "contract_document", "contract_version", "contract_clause",
                    "contract_sla_term", "contract_penalty_tier"]

DOC_SQL = ("SELECT e.region, COUNT(*) AS ticket_count FROM service_ticket t "
           "JOIN enterprise_customer e ON e.id = t.enterprise_id "
           "WHERE t.created_at >= '2026-01-01' AND t.created_at < '2026-10-01' "
           "GROUP BY e.region ORDER BY ticket_count DESC")


def http_json(method: str, path: str, payload: str | dict | None = None, token: str | None = None,
              request_id: str | None = None, timeout: float = 30) -> tuple[int, dict]:
    headers = {}
    data = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = payload.encode("utf-8") if isinstance(payload, str) else json.dumps(payload).encode("utf-8")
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
        raise SystemExit(f"login failed: {username} {body}")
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


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mysql-container", default="enterprise-ops-platform-mysql-1")
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()

    def docker(*cmd: str, env: dict | None = None, timeout: int = 60) -> subprocess.CompletedProcess:
        full_env = None
        if env:
            import os
            full_env = os.environ.copy()
            full_env.update(env)
        return subprocess.run(["docker", *cmd], capture_output=True, text=True, encoding="utf-8",
                              errors="replace", timeout=timeout, env=full_env)

    def mysql_json(select_sql: str) -> list:
        proc = docker("exec", "-e", f"MYSQL_PWD={ROOT_PASSWORD}", args.mysql_container,
                      "mysql", "-uroot", "-N", "--raw", "--default-character-set=utf8mb4",
                      "business_db", "-e", select_sql, timeout=30)
        if proc.returncode != 0:
            raise SystemExit(f"mysql failed: {proc.stderr[-300:]}\nSQL: {select_sql[:200]}")
        out = []
        for line in proc.stdout.splitlines():
            line = line.strip()
            if line:
                out.append(json.loads(line))
        return out

    def checksums() -> dict[str, str]:
        table_list = ",".join(f"business_db.{t}" for t in WHITELIST_TABLES)
        proc = docker("exec", "-e", f"MYSQL_PWD={ROOT_PASSWORD}", args.mysql_container,
                      "mysql", "-uroot", "-N", "--raw", "-e", f"CHECKSUM TABLE {table_list}", timeout=120)
        if proc.returncode != 0:
            raise SystemExit(f"checksum failed: {proc.stderr[-300:]}")
        result = {}
        for line in proc.stdout.splitlines():
            parts = line.split("\t")
            if len(parts) == 2:
                result[parts[0].split(".")[-1]] = parts[1]
        return result

    run = uuid.uuid4().hex[:8]
    seq = 0
    ledger: list[dict] = []
    wait_health()
    report: dict = {
        "name": "m6_sqlquery_contract_check",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True,
                                    cwd=Path(__file__).resolve().parents[1]).stdout.strip(),
        "runId": run,
    }

    ops_token = login("demo_ops_admin")
    ent_token = login("demo_enterprise_admin")
    mgr_token = login("demo_manager")
    agent_token = login("demo_service_agent")
    checks: dict[str, bool] = {}

    def next_rid(tag: str) -> str:
        nonlocal seq
        seq += 1
        return f"m6-{run}-{seq:03d}-{tag}"

    def call(tag: str, body: str | dict, token: str | None = ops_token,
             expect_http: int = 200, expect_code: int = 0,
             expect_reason: str | None = None, expect_sql: str | None = None) -> dict:
        rid = next_rid(tag)
        status, resp = http_json("POST", "/api/v1/agent/sql-query", body, token, rid)
        data = resp.get("data") if isinstance(resp.get("data"), dict) else None
        entry = {
            "tag": tag, "requestId": rid, "http": status,
            "code": resp.get("code"), "reason": resp.get("reason"),
            "message": resp.get("message"), "retryable": resp.get("retryable"),
            "data": data,
            "rawSql": body.get("sql") if isinstance(body, dict) else None,
        }
        ledger.append(entry)
        ok = status == expect_http and resp.get("code") == expect_code
        if expect_reason is not None:
            ok = ok and resp.get("reason") == expect_reason
        entry["ok"] = ok
        if not ok:
            print(f"  [FAIL] {tag}: http={status} code={resp.get('code')} reason={resp.get('reason')} "
                  f"msg={resp.get('message')} (expected http={expect_http} code={expect_code} "
                  f"reason={expect_reason})")
        return entry

    def sql_body(sql: str, limit=None, extra: dict | None = None) -> dict:
        body = {"sql": sql}
        if limit is not None:
            body["limit"] = limit
        if extra:
            body.update(extra)
        return body

    # ---------- 0. 只读基线：16 张白名单表 CHECKSUM ----------
    before_sums = checksums()

    # ---------- 1. 身份 / 角色 ----------
    print("=== auth / role ===")
    unauth = call("no-token", sql_body("SELECT id FROM sales_order LIMIT 1"), token=None,
                  expect_http=401, expect_code=10002, expect_reason="SQL_UNAUTHENTICATED")
    invalid_token = call("bad-token", sql_body("SELECT id FROM sales_order LIMIT 1"), token="not-a-real-token",
                         expect_http=401, expect_code=10002, expect_reason="SQL_UNAUTHENTICATED")
    forbidden_ent = call("role-enterprise", sql_body("SELECT id FROM sales_order LIMIT 1"), token=ent_token,
                         expect_http=403, expect_code=10003, expect_reason="SQL_FORBIDDEN_ROLE")
    forbidden_mgr = call("role-manager", sql_body("SELECT id FROM sales_order LIMIT 1"), token=mgr_token,
                         expect_http=403, expect_code=10003, expect_reason="SQL_FORBIDDEN_ROLE")
    forbidden_agent = call("role-service-agent", sql_body("SELECT id FROM sales_order LIMIT 1"), token=agent_token,
                           expect_http=403, expect_code=10003, expect_reason="SQL_FORBIDDEN_ROLE")
    forged_role = call("forged-role-enterprise", sql_body("SELECT id FROM sales_order LIMIT 1", extra={
        "role": "OPS_ADMIN", "tenantId": "platform", "tenant_id": "platform", "userId": "101",
        "datasetVersion": "evil_v9"}), token=ent_token, expect_http=403, expect_code=10003,
                       expect_reason="SQL_FORBIDDEN_ROLE")
    checks["auth_and_role"] = all(x["ok"] for x in [unauth, invalid_token, forbidden_ent, forbidden_mgr,
                                                    forbidden_agent, forged_role])

    # ---------- 2. 正常子集 & 结果与独立 SQL 复算一致 ----------
    print("=== valid queries ===")
    doc = call("doc-example", sql_body(DOC_SQL, extra={
        "role": "ENTERPRISE_ADMIN", "tenantId": "999", "userId": "999", "datasetVersion": "evil_v9"}))
    # 伪造字段不生效：仍按会话 datasetVersion=sentinelops_data_v2；仍正常返回
    d = doc["data"] or {}
    doc_rows = d.get("rows") or []
    doc_cols = [c["name"] for c in (d.get("columns") or [])]
    doc_ok = (doc["ok"] and doc_cols == ["region", "ticket_count"]
              and d.get("datasetVersion") == "sentinelops_data_v2"
              and d.get("dataAsOf") == "2026-09-30"
              and d.get("rowCount") == len(doc_rows) and d.get("truncated") is False
              and d.get("normalizedSql", "").upper().endswith("LIMIT 101")
              and str(d.get("queryId", "")).startswith("t2s-"))
    # 独立 SQL 直查复算（同一冻结数据）
    expected_rows_raw = mysql_json(
        "SELECT JSON_ARRAY(e.region, COUNT(*)) FROM service_ticket t "
        "JOIN enterprise_customer e ON e.id = t.enterprise_id "
        "WHERE t.created_at >= '2026-01-01' AND t.created_at < '2026-10-01' GROUP BY e.region ORDER BY COUNT(*) DESC")
    expected_rows = [list(x) for x in expected_rows_raw]
    doc_ok = doc_ok and doc_rows == expected_rows
    checks["doc_example_and_recompute"] = doc_ok
    report["docExample"] = {"requestId": doc["requestId"], "queryId": d.get("queryId"),
                            "columns": d.get("columns"), "rowCount": d.get("rowCount"),
                            "truncated": d.get("truncated"), "dataAsOf": d.get("dataAsOf"),
                            "datasetVersion": d.get("datasetVersion"),
                            "normalizedSql": d.get("normalizedSql"),
                            "recomputedMatches": doc_rows == expected_rows}

    left = call("left-join-case", sql_body(
        "SELECT e.region, COUNT(t.id) AS ticket_count, "
        "CASE WHEN COUNT(t.id) > 0 THEN 'Y' ELSE 'N' END AS has_ticket "
        "FROM enterprise_customer e LEFT JOIN service_ticket t ON t.enterprise_id = e.id "
        "GROUP BY e.region ORDER BY e.region"))
    ld = left["data"] or {}
    checks["left_join_case"] = (left["ok"] and ld.get("rowCount") == 6
                                and [c["name"] for c in ld.get("columns", [])] == ["region", "ticket_count", "has_ticket"]
                                and all(r[2] == "Y" for r in ld.get("rows", [])))

    funcs = call("scalar-date-functions", sql_body(
        "SELECT YEAR(o.ordered_at) AS y, QUARTER(o.ordered_at) AS q, MONTH(o.ordered_at) AS m, "
        "DAY(o.ordered_at) AS d, ABS(MIN(o.quantity)) AS min_qty, NULLIF(MAX(o.quantity), 0) AS max_qty, "
        "COALESCE(MAX(o.campaign_id), 0) AS campaign "
        "FROM sales_order o GROUP BY YEAR(o.ordered_at), QUARTER(o.ordered_at), "
        "MONTH(o.ordered_at), DAY(o.ordered_at) ORDER BY y, m, d LIMIT 5"))
    fd = funcs["data"] or {}
    checks["scalar_and_date_functions"] = (funcs["ok"] and fd.get("rowCount") == 5 and fd.get("truncated") is True
                                             and [c["name"] for c in fd.get("columns", [])] ==
                                             ["y", "q", "m", "d", "min_qty", "max_qty", "campaign"])

    monthly = call("groupby-dateformat-sum", sql_body(
        "SELECT DATE_FORMAT(o.ordered_at, '%Y-%m') AS month, COUNT(*) AS order_count, "
        "SUM(o.total_amount) AS total_amount, ROUND(AVG(o.total_amount), 2) AS avg_amount "
        "FROM sales_order o WHERE o.ordered_at >= '2026-01-01' AND o.ordered_at < '2026-07-01' "
        "GROUP BY DATE_FORMAT(o.ordered_at, '%Y-%m') ORDER BY month"))
    md = monthly["data"] or {}
    checks["date_format_and_aggregates"] = (monthly["ok"] and md.get("rowCount", 0) >= 1
                                              and [c["name"] for c in md.get("columns", [])] ==
                                              ["month", "order_count", "total_amount", "avg_amount"])

    contracts = call("contract-clause-group", sql_body(
        "SELECT v.contract_no, COUNT(*) AS clause_count FROM contract_clause c "
        "JOIN contract_version v ON v.version_id = c.version_id "
        "WHERE c.version_id IS NOT NULL GROUP BY v.contract_no "
        "ORDER BY clause_count DESC, v.contract_no ASC LIMIT 3"))
    cd = contracts["data"] or {}
    checks["contract_tables"] = (contracts["ok"] and cd.get("rowCount") == 3
                                 and [c["name"] for c in cd.get("columns", [])] == ["contract_no", "clause_count"])

    backtick = call("backtick-case-in", sql_body(
        "SELECT DISTINCT `s`.`id` AS `order_id`, `s`.`order_no` AS order_no FROM `sales_order` AS `s` "
        "WHERE `s`.`status` IN ('APPROVED', 'COMPLETED') ORDER BY `order_id` LIMIT 3"))
    bd = backtick["data"] or {}
    checks["backtick_case_distinct_in"] = (backtick["ok"] and bd.get("rowCount") == 3
                                            and [c["name"] for c in bd.get("columns", [])] == ["order_id", "order_no"])

    # ---------- 3. LIMIT 语义 / truncated ----------
    print("=== limit / truncated ===")
    limit_cases = [
        ("no-limit-default-100", "SELECT id, ticket_no FROM service_ticket ORDER BY id", None, 100, True, "LIMIT 101"),
        ("body-limit-5", "SELECT id, ticket_no FROM service_ticket ORDER BY id", 5, 5, True, "LIMIT 6"),
        ("body-limit-200", "SELECT id, ticket_no FROM service_ticket ORDER BY id", 200, 200, True, "LIMIT 201"),
        ("sql-limit-10-body-100", "SELECT id, ticket_no FROM service_ticket ORDER BY id LIMIT 10", 100, 10, True, "LIMIT 11"),
        ("sql-limit-500-body-200", "SELECT id, ticket_no FROM service_ticket ORDER BY id LIMIT 500", 200, 200, True, "LIMIT 201"),
        ("sql-limit-50-body-20", "SELECT id, ticket_no FROM service_ticket ORDER BY id LIMIT 50", 20, 20, True, "LIMIT 21"),
        ("sql-limit-100-body-100", "SELECT id, ticket_no FROM service_ticket ORDER BY id LIMIT 100", None, 100, True, "LIMIT 101"),
        # v2：product_package=8 行（< 默认 limit 100）验证小结果不截断
        ("small-result-not-truncated", "SELECT id FROM product_package ORDER BY id", None, 8, False, "LIMIT 101"),
        # v2：enterprise_customer=144 行，SQL LIMIT 恰为行数（body limit 200）→ 不多取、不截断
        ("exact-result-not-truncated", "SELECT id FROM enterprise_customer ORDER BY id LIMIT 144", 200, 144, False, "LIMIT 145"),
        ("zero-rows", "SELECT id FROM sales_order WHERE id < 0", None, 0, False, "LIMIT 101"),
    ]
    limit_passed = True
    limit_details = []
    for tag, sql, lim, exp_rows, exp_trunc, exp_suffix in limit_cases:
        entry = call(tag, sql_body(sql, lim))
        data = entry["data"] or {}
        ok = (entry["ok"] and data.get("rowCount") == exp_rows and len(data.get("rows") or []) == exp_rows
              and data.get("truncated") is exp_trunc
              and str(data.get("normalizedSql", "")).upper().endswith(exp_suffix))
        entry["ok"] = entry["ok"] and ok
        limit_passed = limit_passed and entry["ok"]
        limit_details.append({"tag": tag, "rowCount": data.get("rowCount"), "truncated": data.get("truncated"),
                              "normalizedSql": data.get("normalizedSql")})
    checks["limit_and_truncated"] = limit_passed
    report["limitCases"] = limit_details

    # 无效 limit
    for tag, lim in [("limit-zero", 0), ("limit-201", 201), ("limit-text", "abc"), ("limit-float", 1.5)]:
        e = call(tag, sql_body("SELECT id FROM sales_order", lim), expect_http=400, expect_code=10001,
                 expect_reason="SQL_LIMIT_INVALID")
    bad_sql_limit = call("sql-limit-negative", sql_body("SELECT id FROM sales_order LIMIT -1"),
                         expect_http=400, expect_code=10001, expect_reason="SQL_LIMIT_INVALID")
    checks["invalid_limit"] = all(x["ok"] for x in ledger if x["tag"].startswith(("limit-", "sql-limit-negative")))

    # ---------- 4. 白名单 / 子集 / 功能拒绝 ----------
    print("=== rejected SQL ===")
    rejections = [
        # (tag, sql, expected_reason)
        ("empty-sql", "", "SQL_EMPTY"),
        ("too-long", "SELECT id FROM sales_order WHERE order_no = '" + "x" * 8000 + "'", "SQL_TOO_LONG"),
        ("parse-error", "SELECT FROM WHERE", "SQL_PARSE_ERROR"),
        ("delete", "DELETE FROM service_ticket", "SQL_NOT_SINGLE_SELECT"),
        ("update", "UPDATE sales_order SET status = 'X' WHERE id = 1", "SQL_NOT_SINGLE_SELECT"),
        ("insert", "INSERT INTO sales_order (id) VALUES (1)", "SQL_NOT_SINGLE_SELECT"),
        ("drop", "DROP TABLE sales_order", "SQL_NOT_SINGLE_SELECT"),
        ("multi-statement", "SELECT id FROM sales_order; SELECT id FROM service_ticket", "SQL_NOT_SINGLE_SELECT"),
        ("cte", "WITH t AS (SELECT id FROM sales_order) SELECT id FROM t", "SQL_FEATURE_NOT_ALLOWED"),
        ("union", "SELECT id FROM sales_order UNION SELECT id FROM service_ticket", "SQL_FEATURE_NOT_ALLOWED"),
        ("in-subquery", "SELECT id FROM sales_order WHERE enterprise_id IN (SELECT id FROM enterprise_customer)",
         "SQL_FEATURE_NOT_ALLOWED"),
        ("exists", "SELECT id FROM sales_order WHERE EXISTS (SELECT 1 FROM service_ticket)",
         "SQL_FEATURE_NOT_ALLOWED"),
        ("scalar-subquery", "SELECT id, (SELECT COUNT(*) FROM service_ticket) AS n FROM sales_order",
         "SQL_FEATURE_NOT_ALLOWED"),
        ("derived-table", "SELECT x.id FROM (SELECT id FROM sales_order) x", "SQL_FEATURE_NOT_ALLOWED"),
        ("window", "SELECT ROW_NUMBER() OVER (ORDER BY id) AS rn FROM sales_order", "SQL_FEATURE_NOT_ALLOWED"),
        ("for-update", "SELECT id FROM sales_order FOR UPDATE", "SQL_FEATURE_NOT_ALLOWED"),
        ("comment-dash", "SELECT id FROM sales_order -- comment", "SQL_FEATURE_NOT_ALLOWED"),
        ("comment-block", "SELECT id FROM sales_order /* comment */", "SQL_FEATURE_NOT_ALLOWED"),
        ("comment-hash", "SELECT id FROM sales_order # comment", "SQL_FEATURE_NOT_ALLOWED"),
        ("offset", "SELECT id FROM sales_order LIMIT 5 OFFSET 2", "SQL_FEATURE_NOT_ALLOWED"),
        ("limit-comma", "SELECT id FROM sales_order LIMIT 10, 5", "SQL_FEATURE_NOT_ALLOWED"),
        ("right-join", "SELECT id FROM sales_order RIGHT JOIN service_ticket t ON t.id = sales_order.id",
         "SQL_FEATURE_NOT_ALLOWED"),
        ("cross-join", "SELECT id FROM sales_order CROSS JOIN service_ticket t", "SQL_FEATURE_NOT_ALLOWED"),
        ("natural-join", "SELECT id FROM sales_order NATURAL JOIN service_ticket t", "SQL_FEATURE_NOT_ALLOWED"),
        ("using-join", "SELECT sales_order.id FROM sales_order JOIN service_ticket t USING (id)",
         "SQL_FEATURE_NOT_ALLOWED"),
        ("cast", "SELECT CAST(id AS CHAR) AS x FROM sales_order", "SQL_FEATURE_NOT_ALLOWED"),
        ("select-star", "SELECT * FROM sales_order", "SQL_SELECT_STAR_NOT_ALLOWED"),
        ("select-table-star", "SELECT s.* FROM sales_order s", "SQL_SELECT_STAR_NOT_ALLOWED"),
        ("sum-star", "SELECT SUM(*) FROM sales_order", "SQL_SELECT_STAR_NOT_ALLOWED"),
        ("count-table-star", "SELECT COUNT(s.*) FROM sales_order s", "SQL_SELECT_STAR_NOT_ALLOWED"),
        ("password-hash", "SELECT password_hash FROM user_account", "SQL_COLUMN_NOT_ALLOWED"),
        ("password-hash-alias", "SELECT u.password_hash FROM user_account u", "SQL_COLUMN_NOT_ALLOWED"),
        ("password-hash-backtick", "SELECT u.`password_hash` FROM `user_account` AS `u`", "SQL_COLUMN_NOT_ALLOWED"),
        ("password-hash-upper", "SELECT U.PASSWORD_HASH FROM USER_ACCOUNT U", "SQL_COLUMN_NOT_ALLOWED"),
        ("contact-phone", "SELECT l.contact_phone FROM sales_lead l", "SQL_COLUMN_NOT_ALLOWED"),
        ("source-path", "SELECT cv.source_path FROM contract_version cv", "SQL_COLUMN_NOT_ALLOWED"),
        ("tables-json", "SELECT cv.tables_json FROM contract_version cv", "SQL_COLUMN_NOT_ALLOWED"),
        ("unknown-column", "SELECT no_such_column FROM sales_order", "SQL_COLUMN_NOT_ALLOWED"),
        ("ambiguous-column", "SELECT id FROM sales_order o JOIN service_contract c ON c.order_id = o.id",
         "SQL_COLUMN_NOT_ALLOWED"),
        ("unknown-qualifier", "SELECT x.id FROM sales_order s", "SQL_COLUMN_NOT_ALLOWED"),
        ("alias-original-table", "SELECT sales_order.id FROM sales_order s", "SQL_COLUMN_NOT_ALLOWED"),
        ("sleep", "SELECT SLEEP(1) AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("now", "SELECT NOW() AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("load-file", "SELECT LOAD_FILE('/etc/passwd') AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("rand", "SELECT RAND() AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("user-fn", "SELECT USER() AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("group-concat", "SELECT GROUP_CONCAT(id) AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("concat", "SELECT CONCAT(id, '-', order_no) AS x FROM sales_order", "SQL_FUNCTION_NOT_ALLOWED"),
        ("table-agent-metric", "SELECT id FROM agent_metric_daily", "SQL_TABLE_NOT_ALLOWED"),
        ("table-anomaly", "SELECT metric_id FROM agent_runtime_anomaly", "SQL_TABLE_NOT_ALLOWED"),
        ("table-saved-view", "SELECT id FROM user_saved_view", "SQL_TABLE_NOT_ALLOWED"),
        ("schema-qualified", "SELECT id FROM business_db.sales_order", "SQL_TABLE_NOT_ALLOWED"),
        ("system-table", "SELECT table_name FROM information_schema.tables", "SQL_TABLE_NOT_ALLOWED"),
        ("unknown-table", "SELECT id FROM not_a_real_table", "SQL_TABLE_NOT_ALLOWED"),
        ("no-from", "SELECT 1", "SQL_TABLE_NOT_ALLOWED"),
        ("duplicate-column", "SELECT id, id FROM sales_order", "SQL_DUPLICATE_COLUMN"),
    ]
    for tag, sql, reason in rejections:
        call(tag, sql_body(sql, 100), expect_http=400, expect_code=10001, expect_reason=reason)
    # 成本闸门拒绝（join 爆炸；不执行 SQL）
    costly = call("cost-gate", sql_body(
        "SELECT COUNT(*) AS n FROM sales_order o JOIN service_ticket t ON t.enterprise_id = o.enterprise_id "
        "JOIN service_ticket t2 ON t2.enterprise_id = o.enterprise_id"),
        expect_http=422, expect_code=10006, expect_reason="SQL_COST_REJECTED")
    rejection_tags = {r[0] for r in rejections}
    checks["rejections"] = all(x["ok"] for x in ledger if x["tag"] in rejection_tags)
    checks["cost_gate_rejected"] = costly["ok"]

    # ---------- 5. 只读校验 ----------
    after_sums = checksums()
    checks["business_table_checksums_unchanged"] = before_sums == after_sums
    # 直接以只读账号尝试写入 → 必须被 MySQL 拒绝（只读账号层）
    write_probe = docker("exec", "-e", f"MYSQL_PWD={READONLY_PASSWORD}", args.mysql_container,
                         "mysql", "-h127.0.0.1", "-P3306", "-ubusiness_readonly", "-N",
                         "-e", "CREATE TABLE business_db.m6_write_probe (id INT)", timeout=30)
    probe_table = docker("exec", "-e", f"MYSQL_PWD={ROOT_PASSWORD}", args.mysql_container,
                         "mysql", "-uroot", "-N", "-e", "SHOW TABLES FROM business_db LIKE 'm6_write_probe'", timeout=30)
    readonly_denied = write_probe.returncode != 0 and "denied" in (write_probe.stderr or "").lower()
    checks["readonly_account_write_denied"] = readonly_denied and probe_table.stdout.strip() == ""
    report["readonly"] = {"checksumsBefore": before_sums, "checksumsAfter": after_sums,
                          "checksumsEqual": before_sums == after_sums,
                          "readonlyAccountWriteReturnCode": write_probe.returncode,
                          "readonlyAccountWriteError": (write_probe.stderr or "").strip().splitlines()[-1][:200]
                          if write_probe.stderr else "",
                          "probeTableExists": probe_table.stdout.strip() != ""}

    # ---------- 6. 审计核对 ----------
    print("=== audit verification ===")
    audit_rows_raw = mysql_json(
        "SELECT JSON_OBJECT('query_id', query_id, 'request_id', request_id, 'status', status, "
        "'error_reason', error_reason, 'caller', caller, 'role', role, 'actor_id', actor_id, "
        "'tenant_id', tenant_id, 'tables_hit', tables_hit, 'row_count', row_count, 'truncated', truncated, "
        "'normalized_sql', normalized_sql, 'raw_sql', raw_sql, 'execution_ms', execution_ms, 'error_message', error_message) "
        f"FROM gateway_db.sql_query_audit WHERE request_id LIKE 'm6-{run}-%'")
    audit_by_rid = {row["request_id"]: row for row in audit_rows_raw}
    audit_mismatches = []
    matched = 0
    for entry in ledger:
        row = audit_by_rid.get(entry["requestId"])
        if row is None:
            audit_mismatches.append({"requestId": entry["requestId"], "tag": entry["tag"], "why": "audit row missing"})
            continue
        if entry["http"] == 200:
            data = entry["data"] or {}
            expected_status = "PASS"
        elif entry["http"] in (401, 403):
            expected_status = "DENIED"
        elif entry["http"] == 408 or entry["http"] == 504:
            expected_status = "TIMEOUT"
        elif entry["http"] == 500 or entry["http"] == 503:
            expected_status = "FAILED"
        else:
            expected_status = "REJECTED"
        problems = []
        if row["status"] != expected_status:
            problems.append(f"status={row['status']} expected={expected_status}")
        if entry["http"] == 200:
            if row["query_id"] != data.get("queryId"):
                problems.append("query_id mismatch")
            if row["error_reason"] is not None:
                problems.append("error_reason should be null")
            if row["caller"] != "human:OPS_ADMIN:101" or row["role"] != "OPS_ADMIN" or row["actor_id"] != "101":
                problems.append(f"caller/role/actor mismatch: {row['caller']}/{row['role']}/{row['actor_id']}")
            if row["tenant_id"] != "platform":
                problems.append("tenant mismatch")
            if row["raw_sql"] != entry.get("rawSql"):
                problems.append("raw_sql mismatch")
            if row["normalized_sql"] != data.get("normalizedSql"):
                problems.append("normalized_sql mismatch")
            if row["row_count"] != data.get("rowCount"):
                problems.append("row_count mismatch")
            if int(row["truncated"] or 0) != (1 if data.get("truncated") else 0):
                problems.append("truncated mismatch")
            if not row["tables_hit"]:
                problems.append("tables_hit missing")
            if row["execution_ms"] is None or row["execution_ms"] < 0:
                problems.append("execution_ms missing")
        else:
            if row["error_reason"] != entry["reason"]:
                problems.append(f"error_reason={row['error_reason']} expected={entry['reason']}")
            if expected_status == "DENIED":
                if entry["http"] == 401 and row["caller"] != "anonymous":
                    problems.append(f"unauth caller={row['caller']} expected anonymous")
                if entry["http"] == 403 and row["role"] not in ("ENTERPRISE_ADMIN", "CUSTOMER_MANAGER", "SERVICE_AGENT"):
                    problems.append(f"forbidden role={row['role']}")
        if problems:
            audit_mismatches.append({"requestId": entry["requestId"], "tag": entry["tag"], "why": problems})
        else:
            matched += 1
    checks["audit_one_row_per_request_and_fields"] = (len(audit_rows_raw) == len(ledger)
                                                       and len(audit_mismatches) == 0 and matched == len(ledger))
    report["audit"] = {"ledgerRequests": len(ledger), "auditRowsForRun": len(audit_rows_raw),
                       "matched": matched, "mismatches": audit_mismatches[:20],
                       "sqlQueryAuditTotalRows": mysql_json("SELECT JSON_OBJECT('n', COUNT(*)) FROM gateway_db.sql_query_audit")[0]["n"]}

    # ---------- 7. 回归：既有查询接口不受影响 ----------
    reg_status, reg_body = http_json("POST", "/api/v1/queries", {
        "requestId": f"m6-{run}-reg-1", "metricId": "sales_order_count", "groupBy": [],
        "filters": [], "timeRange": {"start": "2025-07-01", "end": "2026-09-30"}, "limit": 100,
    }, ops_token, request_id=f"m6-{run}-reg-1")
    checks["existing_query_api_regression"] = reg_status == 200 and reg_body.get("code") == 0
    report["regression"] = {"existingQueryApiCode": reg_body.get("code"), "existingQueryApiHttp": reg_status}

    report["checks"] = checks
    report["allPassed"] = all(checks.values())
    report["failures"] = [x for x in ledger if not x.get("ok")]
    report["totalRequests"] = len(ledger)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("\nchecks:", json.dumps(checks, ensure_ascii=False))
    print(f"ledger={len(ledger)} auditRows={len(audit_rows_raw)} mismatches={len(audit_mismatches)}")
    print(f"allPassed={report['allPassed']}")
    print(f"written: {args.output}")
    return 0 if report["allPassed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
