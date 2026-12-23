"""sentinelops_data_v1 登录身份边界检查。

v1 冻结口径：
- 基线只认 2 个可登录 OPS_ADMIN 账号：ops_admin / ops_admin_2；
- 四角色工作台用 overlay 的 4 个 demo 账号（不计入基线）；
- 6 经理 + 6 客服 + 2 企业管理员是**业务参照用户**（无 user_role，不可登录）。

用法：python tools/v1-identity-check.py [base_url]
"""

import json
import sys
import urllib.error
import urllib.request

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
PASSWORD = "demo-only"

EXPECTED_LOGIN = {
    "ops_admin": "OPS_ADMIN",
    "ops_admin_2": "OPS_ADMIN",
    "demo_ops_admin": "OPS_ADMIN",
    "demo_manager": "CUSTOMER_MANAGER",
    "demo_enterprise_admin": "ENTERPRISE_ADMIN",
    "demo_service_agent": "SERVICE_AGENT",
}
REFERENCE_USERS = [
    "manager_01", "manager_06", "service_01", "service_06",
    "enterprise_admin_01", "enterprise_admin_02",
]


def post(path, payload, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = token
    req = urllib.request.Request(
        BASE + path, data=json.dumps(payload).encode(), headers=headers, method="POST"
    )
    try:
        return json.loads(urllib.request.urlopen(req, timeout=20).read())
    except urllib.error.HTTPError as e:
        raw = e.read()
        return json.loads(raw) if raw else {"code": None, "http_error": e.code}


def get(path, token):
    req = urllib.request.Request(BASE + path,
                                 headers={"Authorization": token, "X-Request-Id": "v1-identity-check"})
    try:
        return json.loads(urllib.request.urlopen(req, timeout=20).read())
    except urllib.error.HTTPError as e:
        raw = e.read()
        return json.loads(raw) if raw else {"code": None, "http_error": e.code}


def main():
    results = []
    tokens = {}

    for username, expected_role in EXPECTED_LOGIN.items():
        body = post("/api/v1/auth/login", {"username": username, "password": PASSWORD})
        data = body.get("data") or {}
        roles = data.get("roles") or []
        ok = body.get("code") == 0 and roles == [expected_role]
        results.append((ok, f"可登录 {username} → {expected_role}", f"code={body.get('code')} roles={roles}"))
        if ok:
            tokens[username] = data.get("token")

    for username in REFERENCE_USERS:
        body = post("/api/v1/auth/login", {"username": username, "password": PASSWORD})
        ok = body.get("code") != 0
        results.append((ok, f"参照用户 {username} 不可登录", f"code={body.get('code')} msg={body.get('message')}"))

    token = tokens.get("ops_admin")
    if token:
        latest = get("/api/v1/agent/analytics/latest-date", token)
        stat = (latest.get("data") or {}).get("latest_stat_date") if isinstance(latest.get("data"), dict) else None
        results.append((latest.get("code") == 0 and stat == "2026-09-30",
                        "v1 业务日期锚点 latest-date=2026-09-30", f"stat={stat}"))
    else:
        results.append((False, "v1 业务日期锚点 latest-date=2026-09-30", "ops_admin 未登录"))

    passed = sum(1 for ok, _, _ in results if ok)
    print("\n===== sentinelops_data_v1 登录身份边界 =====")
    for ok, name, detail in results:
        print(f"[{'PASS' if ok else 'FAIL'}] {name} | {detail}")
    print(f"\n{passed}/{len(results)} 通过")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
