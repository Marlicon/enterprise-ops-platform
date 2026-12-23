"""项目二 Text2SQL 适配器参考客户端（示例；不属于项目二仓库，不修改项目二）。

演示如何用「当前登录用户的 token」调用项目一受限只读 SQL 接口，并处理 SQL_* 错误契约：
  - POST /api/v1/auth/login → token（项目二应复用当前用户会话 token，而不是服务账号）
  - POST /api/v1/agent/sql-query → {queryId, columns, rows, rowCount, truncated, ...}
  - 失败时 reason 为 SQL_* 机器码（HTTP 状态见项目一 docs/Text2SQL接入说明.md）

用法（默认连接本机 http://127.0.0.1:8080）：
  python -X utf8 tools/sqlquery_client_sample.py
  PROJECT_ONE_BASE_URL=http://host:8080 SQLQUERY_USER=demo_ops_admin SQLQUERY_PASSWORD=demo-only \
      python -X utf8 tools/sqlquery_client_sample.py "SELECT id FROM sales_order LIMIT 3"
"""
from __future__ import annotations

import json
import os
import sys
import urllib.error
import urllib.request
import uuid


class SqlQueryError(RuntimeError):
    def __init__(self, http_status: int, body: dict):
        self.http_status = http_status
        self.code = body.get("code")
        self.reason = body.get("reason")
        self.retryable = bool(body.get("retryable"))
        self.detail = body.get("message")
        super().__init__(f"sql-query failed: http={http_status} code={self.code} "
                         f"reason={self.reason} retryable={self.retryable} detail={self.detail}")


def _post(base: str, path: str, payload: dict, token: str | None = None,
          request_id: str | None = None, timeout: float = 30) -> dict:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = token
    if request_id:
        headers["X-Request-Id"] = request_id
    req = urllib.request.Request(base.rstrip("/") + path, data=json.dumps(payload).encode("utf-8"),
                                 headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read())
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            body = json.loads(raw) if raw else {}
        except ValueError:
            body = {}
        raise SqlQueryError(exc.code, body) from None


def login(base: str, username: str, password: str) -> str:
    body = _post(base, "/api/v1/auth/login", {"username": username, "password": password})
    if body.get("code") != 0:
        raise SqlQueryError(401, body)
    return body["data"]["token"]


def sql_query(base: str, token: str, sql: str, limit: int | None = None,
              request_id: str | None = None) -> dict:
    """返回 data；失败抛 SqlQueryError（reason 为 SQL_* 机器码，可按 retryable 决定是否重试）。"""
    payload: dict = {"sql": sql}
    if limit is not None:
        payload["limit"] = limit
    body = _post(base, "/api/v1/agent/sql-query", payload, token, request_id or f"t2s-client-{uuid.uuid4().hex[:8]}")
    if body.get("code") != 0:
        # 成功 HTTP 但业务 code 非 0（正常契约下失败均为非 2xx；这里兜底）
        raise SqlQueryError(200, body)
    return body["data"]


def main() -> int:
    base = os.environ.get("PROJECT_ONE_BASE_URL", "http://127.0.0.1:8080")
    username = os.environ.get("SQLQUERY_USER", "demo_ops_admin")
    password = os.environ.get("SQLQUERY_PASSWORD", "demo-only")
    sql = sys.argv[1] if len(sys.argv) > 1 else (
        "SELECT e.region, COUNT(*) AS ticket_count FROM service_ticket t "
        "JOIN enterprise_customer e ON e.id = t.enterprise_id "
        "WHERE t.created_at >= '2026-01-01' AND t.created_at < '2026-10-01' "
        "GROUP BY e.region ORDER BY ticket_count DESC")
    token = login(base, username, password)
    try:
        data = sql_query(base, token, sql, limit=100)
    except SqlQueryError as error:
        print(f"[SQL-ERROR] {error}", file=sys.stderr)
        print(json.dumps({"httpStatus": error.http_status, "code": error.code, "reason": error.reason,
                          "retryable": error.retryable, "detail": error.detail}, ensure_ascii=False))
        return 1
    print(f"queryId={data['queryId']} rowCount={data['rowCount']} truncated={data['truncated']} "
          f"datasetVersion={data['datasetVersion']} dataAsOf={data['dataAsOf']} executionMs={data['executionMs']}")
    print(" | ".join(f"{c['name']}({c['type']})" for c in data["columns"]))
    for row in data["rows"]:
        print(" | ".join("NULL" if v is None else str(v) for v in row))
    print(f"normalizedSql={data['normalizedSql']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
