"""业务完整性改造冒烟测试（v4 / sentinelops_data_v1 口径）。

不导入压测数据，直接在现有库上跑一条最小完整业务闭环，验证：
1. 四个角色登录与接口可达；
2. 建企业/产品 → 客户经理建单 → 运营审批出合同 → 企业建工单(带合同) →
   客服流转至关闭 → 企业满意度 → 受控查询 → enriched 审计；
3. 权限负例：越权角色 10003、非法流转/重复评价 10001。

所有断言基于 code 与关系字段，不写死具体金额；运行后产生的记录留在演示库，
可重复执行（每次用随机编码/名称）。需要先 docker compose up -d --build + 导入 v1 数据包。

注意：本脚本会往 business_db 写入企业/产品/订单/合同/工单/满意度记录，
正式基线测量前请重新导入 sentinelops_data_v1（或重建 mysql-v4 卷）恢复基线。
"""

import json
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:8080/api/v1"
PASSWORD = "demo-only"
results = []


def call(method, path, token=None, body=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = token
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=12) as resp:
            return json.loads(resp.read())
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        # T1.7 起业务错误按语义返回 4xx/5xx，不再一律 HTTP 200；
        # 把 body 里的业务 code/message 提到顶层，保留 http_error 便于核对状态码。
        try:
            payload = json.loads(raw)
            payload["http_error"] = e.code
            return payload
        except (ValueError, TypeError):
            return {"http_error": e.code, "code": None, "body": raw[:200]}


def login(username):
    res = call("POST", "/auth/login", body={"username": username, "password": PASSWORD})
    assert res.get("code") == 0, f"login failed for {username}: {res}"
    return res["data"]["token"]


def check(label, res, expected_code=0):
    code = res.get("code")
    ok = code == expected_code
    results.append((ok, label, code, res.get("message") or res.get("body", "")))
    print(f"[{'PASS' if ok else 'FAIL'}] {label}: code={code} msg={res.get('message') or res.get('body', '')}")
    return res


def main():
    suffix = uuid.uuid4().hex[:6]
    ops = login("demo_ops_admin")
    mgr = login("demo_manager")
    ent = login("demo_enterprise_admin")
    agt = login("demo_service_agent")
    print(f"login ok: ops/mgr/ent/agt; BASE={BASE}\n")

    # 1. 运营建档企业与产品
    enterprise = check("运营建企业", call("POST", "/enterprises", ops, {
        "enterpriseName": f"v1验收企业-{suffix}", "creditCode": f"V1CHK-{suffix}",
        "industry": "制造", "region": "华东",
    }))
    product = check("运营建产品", call("POST", "/products", ops, {
        "productCode": f"V1-PROD-{suffix}", "productName": f"v1验收产品-{suffix}",
        "description": "冒烟验证", "billingCycle": "MONTHLY",
        "monthlyPrice": 99.5, "targetCustomerType": "ENTERPRISE",
    }))

    # 2. 客户经理建订单（星河 id=1）
    order = check("客户经理建订单", call("POST", "/orders", mgr, {
        "enterpriseId": 1, "productId": product["data"]["id"],
        "quantity": 2, "totalAmount": 199.00,
    }))
    assert order["data"]["status"] == "PENDING_APPROVAL"
    order_id = order["data"]["id"]

    # 3. 运营审批自动生成合同
    check("运营审批订单", call("POST", f"/orders/{order_id}/approve", ops))
    contracts = call("GET", f"/contracts?orderId={order_id}&page=1&pageSize=10", ops)
    check("自动生成合同", contracts)
    items = (contracts.get("data") or {}).get("items", [])
    assert len(items) == 1, f"expected exactly one contract, got {len(items)}"
    contract_id = items[0]["id"]

    # 4. 企业管理员基于合同建工单
    ticket = check("企业建工单(带合同)", call("POST", "/tickets", ent, {
        "enterpriseId": 999, "contractId": contract_id,
        "title": f"冒烟工单-{suffix}", "description": "访问异常",
        "category": "CLOUD", "priority": "URGENT",
    }))
    assert ticket["data"]["contractId"] == contract_id
    assert ticket["data"]["slaDeadline"]
    ticket_id = ticket["data"]["id"]

    # 5. 客服逐状态流转
    for target in ("IN_PROGRESS", "RESOLVED", "CLOSED"):
        check(f"流转至 {target}",
              call("POST", f"/tickets/{ticket_id}/transition?targetStatus={target}", agt))

    # 6. 满意度 + 重复评价负例
    check("企业提交满意度", call("POST", f"/tickets/{ticket_id}/satisfaction?score=5", ent))
    check("重复满意度被拒", call("POST", f"/tickets/{ticket_id}/satisfaction?score=4", ent), 10012)

    # 7. 受控查询
    query = check("受控查询", call("POST", "/queries", ops, {
        # 用单日 2026-09-30 的存量合同额（数据基线冻结日），避免跨年扫描触发成本闸门。
        "requestId": f"smoke-{suffix}", "metricId": "active_contract_amount",
        "groupBy": ["region"], "filters": [],
        "timeRange": {"start": "2026-09-30", "end": "2026-09-30"}, "limit": 10,
    }))
    assert len((query.get("data") or {}).get("rows", [])) > 0

    # 8. enriched 审计
    check("enriched 审计视图",
          call("GET", "/audit-views/enriched?page=1&pageSize=3", ops))

    # 负例：角色权限与状态机
    check("客户经理审批被拒", call("POST", f"/orders/{order_id}/approve", mgr), 10003)
    check("客服建产品被拒", call("POST", "/products", agt, {
        "productCode": f"X-{suffix}", "productName": "X", "description": "X",
        "billingCycle": "MONTHLY", "monthlyPrice": 1, "targetCustomerType": "ENTERPRISE",
    }), 10003)
    check("工单逆流转被拒",
          call("POST", f"/tickets/{ticket_id}/transition?targetStatus=OPEN", agt), 10001)

    failed = [r for r in results if not r[0]]
    print(f"\n总计 {len(results)} 项，通过 {len(results) - len(failed)}，失败 {len(failed)}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
