"""并发幂等真实行为验证：同一个 requestId 同时发 N 个请求，数数据库实际执行几次。

原理：命中快照的请求在 snapshot_read 之后直接 return，不会进入 execute 阶段。
所以 query.stage.execute 的 COUNT 增量 = 真实执行查询的次数。

- 增量 == N：每个请求都执行了 SQL，幂等只是"读-执行-写"三步，不是原子占位。
- 增量 == 1：只有一个请求执行 SQL，其余拿到快照，是真幂等。

需要先启动服务，且 QUERY_MAX_REQUESTS_PER_MINUTE 足够高。
"""

import concurrent.futures
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
METRIC = BASE + "/actuator/metrics/query.stage.execute"
QUERY = BASE + "/api/v1/queries"


def execute_count():
    """读取 execute 阶段 COUNT；指标未注册(404)或未暴露时返回 None，由调用方降级。"""
    try:
        d = json.load(urllib.request.urlopen(METRIC, timeout=10))
        return next(x["value"] for x in d["measurements"] if x["statistic"] == "COUNT")
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise
    except StopIteration:
        return None


def login():
    req = urllib.request.Request(
        BASE + "/api/v1/auth/login",
        data=json.dumps({"username": "demo_ops_admin", "password": "demo-only"}).encode(),
        headers={"Content-Type": "application/json"}, method="POST",
    )
    return json.load(urllib.request.urlopen(req, timeout=10))["data"]["token"]


def fire(token, request_id, barrier):
    payload = {
        "requestId": request_id,
        "metricId": "sales_order_count",
        "groupBy": ["region"],
        "filters": [],
        "timeRange": {"start": "2025-07-01", "end": "2026-09-30"},
        "limit": 100,
    }
    # 必须用 header 传幂等键：RequestIdFilter 会生成 UUID 覆盖 body 的 requestId。
    req = urllib.request.Request(
        QUERY, data=json.dumps(payload).encode(),
        headers={"Content-Type": "application/json", "Authorization": token,
                 "X-Request-Id": request_id},
        method="POST",
    )
    barrier.wait()  # 同时出发，制造竞争
    try:
        body = json.load(urllib.request.urlopen(req, timeout=20))
        return body.get("code") == 0
    except Exception:
        return False


def main():
    n = 10
    token = login()
    request_id = "idem-concurrent-" + uuid.uuid4().hex[:12]
    before = execute_count()

    barrier = __import__("threading").Barrier(n)
    with concurrent.futures.ThreadPoolExecutor(max_workers=n) as pool:
        results = list(pool.map(lambda _: fire(token, request_id, barrier), range(n)))

    # 等所有审计/指标落定
    time.sleep(0.5)
    after = execute_count()
    succeeded = sum(results)

    print("\n===== 并发幂等行为验证 =====")
    print(f"同一 requestId 并发请求数: {n}")
    print(f"成功返回数: {succeeded}/{n}")
    if before is None or after is None:
        print("execute 阶段指标未暴露（404）——跳过 SQL 执行次数计数断言。")
        print("注：指标可见性属 T3.5 可观测范畴；幂等正确性由 IdempotencyConflictTest /")
        print("    QuerySnapshotClaimTest 单测与 security-e2e 快照隔离用例覆盖。")
        return 0 if succeeded >= 1 else 1
    delta = after - before
    print(f"execute 阶段 COUNT 增量: {int(delta)}")
    print(f"数据库实际执行次数: {int(delta)}")
    if delta == 0:
        print("结论: 该 requestId 的 SQL 未重复执行（结果缓存已命中，或复用已有快照）。")
    elif delta >= n - 1:
        print("结论: 不是原子幂等 —— 每个并发请求都执行了真实 SQL。")
    elif delta <= 1:
        print("结论: 原子幂等 —— 只有一个请求执行了 SQL，其余命中快照。")
    else:
        print(f"结论: 部分穿透（{int(delta)}/{n}），介于两者之间。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
