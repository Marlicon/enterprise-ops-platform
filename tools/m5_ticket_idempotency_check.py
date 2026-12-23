"""M5 工单创建幂等验收（sentinelops_data_v1，真实 MySQL + HTTP）。

验证整改/报障工单在“当前用户身份”下的写路径幂等边界：
A. 同一 token、同一 Idempotency-Key、同一请求体，10 个并发 → 只建 1 张工单；
   成功响应指向同一 ticketId；其余为 IDEMPOTENCY_CONFLICT(10015 或提示 retry later)；
B. 顺序重放同 key 同体 → 200 返回原工单（不新增）；
C. 同 key 换参数（title 改）→ 10015 冲突、不新增；
D. 身份来自会话：ENTERPRISE_ADMIN 请求体 enterpriseId=999 被忽略，落库 enterprise_id=1、created_by=演示管理员 id；
E. 操作者隔离：另一操作者用同一 key + 同参数 → 各自一张（按 actor+key 幂等）；
F. 不留重复：DB 中每种幂等键各只有 1 张工单。

用法：python -X utf8 tools/m5_ticket_idempotency_check.py --output Plan/evidence/m5_ticket_idempotency_20261218.json
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime
from pathlib import Path

BASE = "http://127.0.0.1:8080"
ROOT_PASSWORD = "change-me-root"


def http_json(method: str, path: str, payload: dict | None = None, token: str | None = None,
              headers: dict | None = None, timeout: float = 30) -> tuple[float, int, dict]:
    h = dict(headers or {})
    data = None
    if payload is not None:
        h["Content-Type"] = "application/json"
        data = json.dumps(payload).encode("utf-8")
    if token:
        h["Authorization"] = token
    started = time.perf_counter()
    req = urllib.request.Request(BASE + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read()
            return (time.perf_counter() - started) * 1000, resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as exc:
        raw = exc.read()
        try:
            body = json.loads(raw) if raw else {}
        except ValueError:
            body = {}
        return (time.perf_counter() - started) * 1000, exc.code, body


def login(username: str) -> str:
    _, status, body = http_json("POST", "/api/v1/auth/login", {"username": username, "password": "demo-only"})
    if status != 200 or body.get("code") != 0:
        raise SystemExit(f"login failed {username}: {body}")
    return body["data"]["token"]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--mysql-container", default="enterprise-ops-platform-mysql-1")
    ap.add_argument("--output", type=Path, required=True)
    args = ap.parse_args()

    def mysql(sql: str) -> list[list[str]]:
        proc = subprocess.run(
            ["docker", "exec", "-e", f"MYSQL_PWD={ROOT_PASSWORD}", args.mysql_container,
             "mysql", "-uroot", "-N", "--raw", "business_db", "-e", sql],
            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=30)
        if proc.returncode != 0:
            raise SystemExit(f"mysql failed: {proc.stderr[-400:]}\nSQL: {sql[:200]}")
        return [line.split("\t") for line in proc.stdout.splitlines() if line.strip()]

    suffix = uuid.uuid4().hex[:8]
    # 用 ASCII 标题，避免 Windows → docker exec → mysql 命令行中文编码干扰 WHERE 比对。
    title = f"M5-idem-{suffix}"
    contract_id = int(mysql(f"SELECT id FROM service_contract WHERE enterprise_id=1 ORDER BY id LIMIT 1")[0][0])
    admin_actor = int(mysql("SELECT id FROM user_account WHERE username='demo_enterprise_admin'")[0][0])
    agent_actor = int(mysql("SELECT id FROM user_account WHERE username='demo_service_agent'")[0][0])
    report: dict = {
        "name": "m5_ticket_idempotency_check",
        "generatedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
        "gitCommit": subprocess.run(["git", "rev-parse", "HEAD"],
                                    cwd=Path(__file__).resolve().parents[1],
                                    capture_output=True, text=True).stdout.strip(),
        "fixture": {"title": title, "contractId": contract_id,
                    "adminActor": admin_actor, "agentActor": agent_actor},
    }
    admin = login("demo_enterprise_admin")
    agent = login("demo_service_agent")
    key = f"m5-ticket-{suffix}-A"
    # ENTERPRISE_ADMIN 的 enterpriseId 由会话决定（1）；请求体故意填 999 验证被忽略。
    body = {"enterpriseId": 999, "contractId": contract_id, "title": title,
            "description": "M5 ticket idempotency: concurrent/replay/changed-params/session-identity",
            "category": "CLOUD", "priority": "URGENT"}

    def before_count() -> int:
        return int(mysql(f"SELECT COUNT(*) FROM service_ticket WHERE title='{title}'")[0][0])

    def tickets_for_title() -> list[dict]:
        rows = mysql(f"SELECT id, enterprise_id, created_by, status, title FROM service_ticket WHERE title='{title}' ORDER BY id")
        return [{"id": int(r[0]), "enterpriseId": int(r[1]), "createdBy": int(r[2]), "status": r[3]} for r in rows]

    before = before_count()
    n = 10
    barrier = threading.Barrier(n)

    def post_ticket(token: str, idem_key: str | None, payload: dict):
        headers = {"Idempotency-Key": idem_key} if idem_key else {}
        barrier_wait = None  # placeholder for readability
        lat, status, resp = http_json("POST", "/api/v1/tickets", payload, token, headers=headers, timeout=40)
        return {"latencyMs": round(lat, 1), "httpStatus": status,
                "code": resp.get("code"), "message": resp.get("message"),
                "ticketId": ((resp.get("data") or {}).get("id") if isinstance(resp.get("data"), dict) else None),
                "enterpriseId": ((resp.get("data") or {}).get("enterpriseId") if isinstance(resp.get("data"), dict) else None)}

    def concurrent_client():
        barrier.wait()
        return post_ticket(admin, key, body)

    with concurrent.futures.ThreadPoolExecutor(max_workers=n) as pool:
        concurrent_results = list(pool.map(lambda _: concurrent_client(), range(n)))
    after_concurrent = before_count()
    ticket_rows = tickets_for_title()
    codes: dict[str, int] = {}
    for r in concurrent_results:
        codes[str(r["code"])] = codes.get(str(r["code"]), 0) + 1
    success_ids = sorted({r["ticketId"] for r in concurrent_results if r["code"] == 0 and r["ticketId"] is not None})
    report["concurrent"] = {
        "requests": n, "codes": codes,
        "successIds": success_ids,
        "httpStatuses": sorted({r["httpStatus"] for r in concurrent_results}),
        "latenciesMs": {"p50": sorted(r["latencyMs"] for r in concurrent_results)[n // 2],
                        "max": max(r["latencyMs"] for r in concurrent_results)},
        "ticketRowsBefore": before, "ticketRowsAfter": after_concurrent,
        "ticketsForTitle": ticket_rows,
    }
    assert success_ids, "至少应有 1 个并发请求成功"
    first_id = success_ids[0]

    # B. 顺序重放同 key 同体
    replay = post_ticket(admin, key, body)
    after_replay = before_count()
    report["replay"] = {"result": replay, "ticketRowsAfter": after_replay}

    # C. 同 key 换参数
    changed = dict(body, title=title + "-changed")
    conflict = post_ticket(admin, key, changed)
    after_conflict = before_count()
    report["sameKeyDifferentParams"] = {"result": conflict, "ticketRowsAfter": after_conflict}

    # D. 会话身份
    row = mysql(f"SELECT enterprise_id, created_by FROM service_ticket WHERE id={first_id}")[0]
    report["identity"] = {"ticketId": first_id, "enterpriseIdInDb": int(row[0]),
                          "createdByInDb": int(row[1]),
                          "expectedEnterpriseId": 1, "expectedCreatedBy": admin_actor}

    # E. 操作者隔离：另一操作者（客服）用同一 key 与相同参数 → 独立一张
    # 客服的 enterpriseId 取请求体（必须与企业 1 的合同一致）；同 key/同业务体/不同 actor → 独立幂等域。
    agent_result = post_ticket(agent, key, dict(body, enterpriseId=1))
    after_agent = before_count()
    report["actorIsolation"] = {"result": agent_result, "ticketRowsAfter": after_agent}

    report["final"] = {
        "ticketsForTitle": tickets_for_title(),
        "ticketRows": after_agent,
        "expectedTicketRows": before + 2,  # 管理员 1 张 + 客服 1 张
        "idempotencyRows": int(mysql(
            f"SELECT COUNT(*) FROM ticket_idempotency WHERE idempotency_key='{key}'")[0][0]),
    }
    report["checks"] = {
        "concurrentOnlyOneTicket": after_concurrent == before + 1 and len(ticket_rows) == 1 and success_ids == [first_id],
        "replaySameTicket": replay["code"] == 0 and replay["ticketId"] == first_id and after_replay == after_concurrent,
        "differentParamsConflict": conflict["code"] == 10015 and after_conflict == after_replay,
        "identityFromSession": int(row[0]) == 1 and int(row[1]) == admin_actor,
        "actorIsolation": agent_result["code"] == 0 and agent_result["ticketId"] != first_id
        and after_agent == before + 2,
        "noDuplicateTickets": len(report["final"]["ticketsForTitle"]) == 2,
    }
    report["allPassed"] = all(report["checks"].values())
    print(json.dumps(report, ensure_ascii=False, indent=2))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"\nwritten: {args.output}")
    return 0 if report["allPassed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
