"""Standard-library load test for the enterprise API and the controlled query gateway.

Modes:
  list     GET  /api/v1/enterprises        (default, no auth needed beyond login)
  gateway  POST /api/v1/queries             (logs in first, sends a real metric query)
  pagination  GET /api/v1/orders (OFFSET) vs /api/v1/orders/cursor (keyset)

Gateway mode has two request-id strategies:
  --id-mode unique  (default) unique requestId per call -> measures full cold path
  --id-mode repeat  reuse a small pool of requestIds -> measures real idempotency hits

Use --metric to switch between a cheap 2-row metric and a heavy 100k-row aggregate.
If rate limiting is active, raise QUERY_MAX_REQUESTS_PER_MINUTE before benchmarking,
otherwise most calls will be 429.
"""

import argparse
import concurrent.futures
import json
import statistics
import time
import urllib.error
import urllib.request
import uuid


QUERY_PAYLOAD = {
    "metricId": "sales_order_count",
    "groupBy": ["status"],
    "filters": [],
    "timeRange": {"start": "2026-01-01", "end": "2026-12-31"},
    "limit": 100,
}


def _post_json(url: str, payload: dict, token: str | None = None, timeout: float = 10,
               request_id: str | None = None) -> dict:
    headers = {"Content-Type": "application/json"}
    if request_id:
        # RequestIdFilter 以 header 为权威来源；只在 body 放 requestId 不会命中幂等。
        headers["X-Request-Id"] = request_id
    if token:
        headers["Authorization"] = token
    request = urllib.request.Request(
        url,
        data=json.dumps(payload).encode("utf-8"),
        headers=headers,
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def login(base_url: str, username: str, password: str, timeout: float = 10) -> str:
    body = _post_json(
        f"{base_url.rstrip('/')}/api/v1/auth/login",
        {"username": username, "password": password},
        timeout=timeout,
    )
    token = (body.get("data") or {}).get("token")
    if body.get("code") != 0 or not token:
        raise SystemExit(f"login failed: {body}")
    return token


def request_list(base_url: str, sequence: int, token: str | None = None,
                 timeout: float = 10) -> tuple[float, bool]:
    url = f"{base_url.rstrip('/')}/api/v1/enterprises?page=1&pageSize=20"
    headers = {"X-Request-Id": f"load-list-{sequence}"}
    if token:
        headers["Authorization"] = token
    request = urllib.request.Request(url, headers=headers)
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            response.read()
            return (time.perf_counter() - started) * 1000, 200 <= response.status < 300
    except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
        return (time.perf_counter() - started) * 1000, False


def request_gateway(base_url: str, token: str, sequence: int, timeout: float,
                    metric: str, id_mode: str, id_pool: int) -> tuple[float, bool]:
    if id_mode == "repeat":
        # 复用少量 requestId：模拟真实业务的重复查询，让幂等快照真正命中。
        request_id = f"load-repeat-{sequence % id_pool}"
    else:
        request_id = f"load-gw-{sequence}-{uuid.uuid4().hex[:8]}"
    payload = dict(QUERY_PAYLOAD, metricId=metric, requestId=request_id)
    started = time.perf_counter()
    try:
        body = _post_json(f"{base_url.rstrip('/')}/api/v1/queries", payload, token,
                          timeout=timeout, request_id=request_id)
        return (time.perf_counter() - started) * 1000, body.get("code") == 0
    except (urllib.error.URLError, TimeoutError, ConnectionError, OSError):
        return (time.perf_counter() - started) * 1000, False


def request_pagination(base_url: str, token: str, sequence: int, page: int,
                       timeout: float) -> tuple[float, float, bool]:
    """同一深度分别跑 OFFSET 与游标分页，输出两组延迟。"""
    base = base_url.rstrip("/")

    def call(url: str) -> tuple[float, bool]:
        started = time.perf_counter()
        try:
            req = urllib.request.Request(url, headers={"Authorization": token,
                                                      "X-Request-Id": f"page-{sequence}-{page}"})
            with urllib.request.urlopen(req, timeout=timeout) as response:
                response.read()
                return (time.perf_counter() - started) * 1000, True
        except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError, OSError):
            return (time.perf_counter() - started) * 1000, False

    offset_url = f"{base}/api/v1/orders?page={page}&pageSize=100"
    cursor_url = f"{base}/api/v1/orders/cursor?afterId={max(0, page - 1) * 100}&limit=100"
    offset_ms, ok1 = call(offset_url)
    cursor_ms, ok2 = call(cursor_url)
    return offset_ms, cursor_ms, ok1 and ok2


def percentile(values: list[float], ratio: float) -> float:
    if not values:
        return 0
    ordered = sorted(values)
    index = min(len(ordered) - 1, int(len(ordered) * ratio))
    return ordered[index]


def main() -> None:
    parser = argparse.ArgumentParser(description="Run a concurrent API load test.")
    parser.add_argument("--url", default="http://localhost:8080")
    parser.add_argument("--mode", choices=("list", "gateway", "pagination"), default="list")
    parser.add_argument("--concurrency", type=int, default=100)
    parser.add_argument("--requests", type=int, default=1000)
    parser.add_argument("--username", default="ops_admin", help="gateway mode login user")
    parser.add_argument("--password", default="demo-only", help="gateway mode login password")
    parser.add_argument("--timeout", type=float, default=10, help="per-request timeout seconds")
    parser.add_argument("--metric", default="sales_order_count", help="metricId to query")
    parser.add_argument("--id-mode", choices=("unique", "repeat"), default="unique",
                        help="unique: full cold path; repeat: idempotency snapshot hits")
    parser.add_argument("--id-pool", type=int, default=100,
                        help="number of distinct requestIds when --id-mode=repeat")
    parser.add_argument("--page", type=int, default=100,
                        help="target page depth for pagination mode")
    args = parser.parse_args()
    if args.concurrency < 1 or args.requests < 1:
        raise SystemExit("--concurrency and --requests must be positive")

    # list 与 gateway 都需要登录：业务接口全部走 Sa-Token 鉴权，匿名一律 10002
    token = login(args.url, args.username, args.password, timeout=args.timeout)

    started = time.perf_counter()
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.concurrency) as executor:
        if args.mode == "gateway":
            results = list(executor.map(
                lambda sequence: request_gateway(args.url, token, sequence, args.timeout,
                                                 args.metric, args.id_mode, args.id_pool),
                range(args.requests),
            ))
        elif args.mode == "pagination":
            results = list(executor.map(
                lambda sequence: request_pagination(args.url, token, sequence, args.page,
                                                    args.timeout),
                range(args.requests),
            ))
        else:
            results = list(executor.map(
                lambda sequence: request_list(args.url, sequence, token, args.timeout),
                range(args.requests),
            ))
    elapsed = time.perf_counter() - started
    latencies = [item[0] for item in results] if args.mode == "pagination" else [latency for latency, _ in results]
    successes = sum(1 for item in results if item[-1])
    summary = {
        "mode": args.mode,
        "endpoint": ("/api/v1/queries" if args.mode == "gateway"
                     else "/api/v1/orders (OFFSET vs cursor)" if args.mode == "pagination"
                     else "/api/v1/enterprises"),
        "metric": args.metric if args.mode == "gateway" else None,
        "idMode": args.id_mode if args.mode == "gateway" else None,
        "requests": args.requests,
        "concurrency": args.concurrency,
        "successes": successes,
        "errors": args.requests - successes,
        "errorRate": round((args.requests - successes) / args.requests, 4),
        "throughputPerSecond": round(args.requests / elapsed, 2),
        "p50Ms": round(statistics.median(latencies), 2),
        "p95Ms": round(percentile(latencies, 0.95), 2),
        "elapsedSeconds": round(elapsed, 2),
    }
    if args.mode == "pagination":
        offset_latencies = [item[0] for item in results]
        cursor_latencies = [item[1] for item in results]
        summary["pageDepth"] = args.page
        summary["offsetP50Ms"] = round(statistics.median(offset_latencies), 2)
        summary["offsetP95Ms"] = round(percentile(offset_latencies, 0.95), 2)
        summary["cursorP50Ms"] = round(statistics.median(cursor_latencies), 2)
        summary["cursorP95Ms"] = round(percentile(cursor_latencies, 0.95), 2)
        summary["improvementP95Ratio"] = round(
            percentile(offset_latencies, 0.95) / max(0.01, percentile(cursor_latencies, 0.95)), 2)
        summary["successes"] = sum(1 for item in results if item[2])
        summary["errors"] = args.requests - summary["successes"]
        summary["errorRate"] = round(summary["errors"] / args.requests, 4)
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    if args.mode == "gateway" and successes < args.requests:
        print("Hint: gateway mode enforces rate limiting; set QUERY_MAX_REQUESTS_PER_MINUTE higher "
              "before benchmarking if you see 429 responses.", file=__import__("sys").stderr)


if __name__ == "__main__":
    main()
