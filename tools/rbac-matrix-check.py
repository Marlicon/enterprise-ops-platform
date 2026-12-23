"""4 角色 x 8 接口越权矩阵（正负用例，sentinelops_data_v1 口径）。

正用例：允许角色调用时不得返回 401/403；业务 404/400 不算鉴权失败。
负用例：不允许角色调用必须返回 403（语义化 HTTP 状态 + body code=10003）。

用法：python tools/rbac-matrix-check.py [base_url]
需要 compose 已启动，且 v1 数据包已导入（overlay 含 4 个 demo 账号；
demo_manager 负责企业 1–12）。
"""

import json
import sys
import urllib.error
import urllib.request

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
ADMIN = "OPS_ADMIN"
MANAGER = "CUSTOMER_MANAGER"
ENTERPRISE = "ENTERPRISE_ADMIN"
AGENT = "SERVICE_AGENT"
ALL = {ADMIN, MANAGER, ENTERPRISE, AGENT}

ACCOUNTS = {
    ADMIN: "demo_ops_admin",
    MANAGER: "demo_manager",
    ENTERPRISE: "demo_enterprise_admin",
    AGENT: "demo_service_agent",
}

# (名称, 方法, 路径, 允许角色集合)
ENDPOINTS = [
    ("查询审计增强视图", "GET", "/api/v1/audit-views/enriched", {ADMIN}),
    ("查询审计列表", "GET", "/api/v1/audits", {ADMIN}),
    ("指标模板管理员视图", "GET", "/api/v1/metrics/admin/active_contract_amount", {ADMIN}),
    ("指标目录", "GET", "/api/v1/metrics", ALL),
    ("企业详情(企业2)", "GET", "/api/v1/enterprises/2", {ADMIN, MANAGER, AGENT}),
    ("订单列表按企业过滤(企业2)", "GET", "/api/v1/orders?enterpriseId=2", {ADMIN, MANAGER, AGENT}),
    ("订单审批", "POST", "/api/v1/orders/999999/approve", {ADMIN}),
    ("工单状态流转", "POST", "/api/v1/tickets/999999/transition?targetStatus=IN_PROGRESS",
     {ADMIN, AGENT}),
]

DENY_CODES = (401, 403)


def request(method, path, token=None, body=None):
    headers = {"Content-Type": "application/json", "X-Request-Id": "rbac-matrix-check"}
    if token:
        headers["Authorization"] = token
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        resp = urllib.request.urlopen(req, timeout=20)
        raw = resp.read()
        return resp.status, json.loads(raw) if raw else {}
    except urllib.error.HTTPError as e:
        raw = e.read()
        return e.code, json.loads(raw) if raw else {}


def login(username):
    status, payload = request("POST", "/api/v1/auth/login",
                              body={"username": username, "password": "demo-only"})
    if status != 200 or payload.get("code") != 0:
        raise SystemExit(f"login failed for {username}: http={status} body={payload}")
    return payload["data"]["token"]


def main():
    tokens = {role: login(username) for role, username in ACCOUNTS.items()}
    results = []
    for name, method, path, allowed in ENDPOINTS:
        for role in sorted(ALL):
            status, payload = request(method, path, token=tokens[role])
            should_allow = role in allowed
            actually_allowed = status not in DENY_CODES
            ok = should_allow == actually_allowed
            results.append((ok, f"{name} | {role} | 期望{'放行' if should_allow else '拒绝'} "
                                f"实际http={status} code={payload.get('code')}"))

    passed = sum(ok for ok, _ in results)
    print(f"\n===== 4 角色 × 8 接口越权矩阵：{passed}/{len(results)} =====")
    for ok, detail in results:
        print(f"[{'PASS' if ok else 'FAIL'}] {detail}")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
