"""v1 数据范围与快照隔离检查（四角色数据作用域）。

用 sentinelops_data_v1 的演示账号验证最小数据范围实现：
- demo_ops_admin：平台运营，全局（v1 订单 864 条，6 个区域）；
- demo_manager：演示客户经理，负责企业 1–12（v1 订单 144 条，5 个区域）；
- demo_enterprise_admin：企业 1 管理员，只看本企业（v1 订单 12 条）。

断言（基准值动态取自各自正常查询，不写死金额）：
1. 三个作用域结果不同且 ops > manager > enterprise；
2. 正常重复查询结果稳定；
3. 快照不跨作用域：ops 写过的 requestId，企业管理员用同一 requestId 仍拿到自己基准；
4. 请求体伪造 tenantId / enterpriseId / role 不生效；
5. header 指定 requestId 不越权；
6. 企业台账范围：客户经理 12 家、企业管理员 1 家、平台运营 72 家以上。

用法：python tools/security-e2e-check.py [base_url]
"""

import json
import sys
import urllib.error
import urllib.request
import uuid

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
PASSWORD = "demo-only"
# 每次运行用新的幂等键后缀：上次运行即使把某个 requestId 绑到旧指纹，也不会撞 IDEMPOTENCY_CONFLICT。
RUN_ID = uuid.uuid4().hex[:8]


def read_body(resp):
    return json.load(resp)


def post(path, payload, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = token
    req = urllib.request.Request(
        BASE + path, data=json.dumps(payload).encode(), headers=headers, method="POST"
    )
    try:
        return read_body(urllib.request.urlopen(req, timeout=20))
    except urllib.error.HTTPError as e:
        return read_body(e)


def get(path, token):
    req = urllib.request.Request(
        BASE + path, headers={"Authorization": token, "X-Request-Id": "v1-scope-check"}
    )
    try:
        return read_body(urllib.request.urlopen(req, timeout=20))
    except urllib.error.HTTPError as e:
        return read_body(e)


def login(username):
    body = post("/api/v1/auth/login", {"username": username, "password": PASSWORD})
    if body.get("code") != 0:
        raise SystemExit(f"login failed for {username}: {body}")
    return body["data"]["token"]


def query(token, request_id, extra_payload=None, header_request_id=None):
    payload = {
        "requestId": request_id,
        "metricId": "sales_order_count",
        "groupBy": ["region"],
        "filters": [],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"},
        "limit": 100,
    }
    if extra_payload:
        payload.update(extra_payload)
    # RequestIdFilter 会用 header 覆盖 body 的 requestId，必须用 header 显式指定幂等键。
    effective_id = f"{header_request_id or request_id}-{RUN_ID}"
    req = urllib.request.Request(
        BASE + "/api/v1/queries", data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json", "Authorization": token,
                 "X-Request-Id": effective_id},
        method="POST",
    )
    try:
        return read_body(urllib.request.urlopen(req, timeout=20))
    except urllib.error.HTTPError as e:
        return read_body(e)


def total(body):
    rows = (body.get("data") or {}).get("rows") or []
    return sum(float(r.get("total", 0) or 0) for r in rows)


def enterprise_total(token):
    body = get("/api/v1/enterprises?page=1&pageSize=1", token)
    return (body.get("data") or {}).get("total")


def main():
    token_ops = login("demo_ops_admin")
    token_mgr = login("demo_manager")
    token_ent = login("demo_enterprise_admin")
    results = []

    # 0. 动态基准：各自正常查询的结果
    base_ops = total(query(token_ops, "v1-baseline-ops"))
    base_mgr = total(query(token_mgr, "v1-baseline-mgr"))
    base_ent = total(query(token_ent, "v1-baseline-ent"))
    if not (base_ops > base_mgr > base_ent > 0):
        raise SystemExit(
            f"scope baseline unexpected: ops={base_ops}, mgr={base_mgr}, ent={base_ent}"
        )

    results.append((base_ops > base_mgr > base_ent > 0,
                    "1. 作用域层级 ops > manager > enterprise",
                    f"ops={base_ops:.0f} > manager={base_mgr:.0f} > enterprise={base_ent:.0f}"))

    # 2. 正常重复查询结果稳定
    again_ops = total(query(token_ops, "v1-normal-ops"))
    again_mgr = total(query(token_mgr, "v1-normal-mgr"))
    again_ent = total(query(token_ent, "v1-normal-ent"))
    ok = again_ops == base_ops and again_mgr == base_mgr and again_ent == base_ent
    results.append((ok, "2. 正常重复查询稳定",
                    f"ops={again_ops:.0f}, manager={again_mgr:.0f}, enterprise={again_ent:.0f}"))

    # 3. 快照不跨作用域：ops 先写 shared requestId；企业管理员/经理用同一 requestId 仍拿自己的基准
    shared_id = "v1-shared-request-id"
    query(token_ops, shared_id)
    amt_shared_ent = total(query(token_ent, shared_id))
    amt_shared_mgr = total(query(token_mgr, shared_id))
    ok = (amt_shared_ent == base_ent and amt_shared_mgr == base_mgr
          and amt_shared_ent != base_ops)
    results.append((ok, "3. 快照不跨作用域串数据",
                    f"用 ops 的 requestId：enterprise 拿到 {amt_shared_ent:.0f}（应 {base_ent:.0f}），"
                    f"manager 拿到 {amt_shared_mgr:.0f}（应 {base_mgr:.0f}），不是 ops 的 {base_ops:.0f}"))

    # 4. 伪造 tenantId / enterpriseId / role：必须被忽略（身份只从 token 会话取）
    forged = query(token_ent, "v1-forged", {
        "tenantId": "platform", "enterpriseId": 2, "role": "OPS_ADMIN",
    })
    amt_forged = total(forged)
    ok = amt_forged == base_ent and amt_forged != base_ops
    results.append((ok, "4. 伪造 tenantId/enterpriseId/role 被忽略",
                    f"企业管理员塞入平台参数后仍拿到 {amt_forged:.0f}（应 {base_ent:.0f}）"))

    # 5. header 指定 requestId 也不越权
    amt_h = total(query(token_ent, "v1-body-id", header_request_id="v1-header-id"))
    ok = amt_h == base_ent
    results.append((ok, "5. header requestId 覆盖也不越权",
                    f"header 指定幂等键后拿到 {amt_h:.0f}（应 {base_ent:.0f}）"))

    # 6. 企业台账作用域
    ent_ops = enterprise_total(token_ops)
    ent_mgr = enterprise_total(token_mgr)
    ent_ent = enterprise_total(token_ent)
    ok = ent_mgr == 12 and ent_ent == 1 and ent_ops >= 72
    results.append((ok, "6. 企业台账作用域：运营≥72 / 经理12 / 企业管理员1",
                    f"ops={ent_ops}, manager={ent_mgr}, enterprise={ent_ent}"))

    print("\n===== v1 数据范围与快照隔离检查 =====")
    print(f"动态基准: ops={base_ops:.0f}, manager={base_mgr:.0f}, enterprise={base_ent:.0f}")
    passed = 0
    for ok, name, detail in results:
        print(f"[{'PASS' if ok else 'FAIL'}] {name}")
        print(f"       {detail}")
        passed += 1 if ok else 0
    print(f"\n{passed}/{len(results)} 通过")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
