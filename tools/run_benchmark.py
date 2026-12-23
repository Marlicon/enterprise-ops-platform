"""Run load_test.py while sampling query-gateway Actuator metrics.

The plain load_test.py reports latency/throughput. This wrapper adds the
thread-pool occupancy and gate counters required by the benchmark report.

Example:
    python -X utf8 tools/run_benchmark.py --mode gateway \
        --concurrency 100 --requests 1000 --metric active_contract_amount \
        --output test-data/benchmark-functional-gateway.json
"""

import argparse
import json
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
from pathlib import Path


SAMPLE_METRICS = (
    ("executor.active", "queryTaskExecutor.active"),
    ("executor.queued", "queryTaskExecutor.queued"),
    ("executor.queue.remaining", "queryTaskExecutor.queueRemaining"),
    ("query.isolation.rejected", "isolationRejected"),
    ("query.isolation.cancelled", "isolationCancelled"),
    ("query.cost.gate.allow", "costGateAllow"),
    ("query.cost.gate.reject", "costGateReject"),
    ("query.cost.explain.cache.hit", "explainCacheHit"),
    ("hikaricp.connections.active", "dbPoolActive"),
    ("hikaricp.connections.pending", "dbPoolPending"),
)


def read_metric(base: str, name: str, tag: str | None = None) -> float | None:
    query = {"tag": tag} if tag else {}
    url = f"{base.rstrip('/')}/actuator/metrics/{name}"
    if query:
        url += "?" + urllib.parse.urlencode(query)
    try:
        with urllib.request.urlopen(url, timeout=2) as response:
            body = json.loads(response.read().decode("utf-8"))
        measurements = body.get("measurements") or []
        return float(measurements[0]["value"]) if measurements else None
    except Exception:
        return None


class Sampler(threading.Thread):
    def __init__(self, actuator: str, interval: float):
        super().__init__(daemon=True)
        self.actuator = actuator
        self.interval = interval
        self.stop_event = threading.Event()
        self.samples: list[dict[str, float]] = []

    def run(self) -> None:
        while not self.stop_event.is_set():
            sample: dict[str, float] = {}
            for name, label in SAMPLE_METRICS:
                tag = "name:queryTaskExecutor" if label.startswith("queryTaskExecutor") else None
                if label.startswith("dbPool"):
                    tag = "name:queryDataSource"
                value = read_metric(self.actuator, name, tag)
                if value is not None:
                    sample[label] = value
            if sample:
                self.samples.append(sample)
            self.stop_event.wait(self.interval)

    def finish(self) -> dict:
        self.stop_event.set()
        self.join(timeout=3)
        summary: dict[str, float | int] = {}
        for _, label in SAMPLE_METRICS:
            values = [s[label] for s in self.samples if label in s]
            if not values:
                continue
            summary[label + "Max"] = max(values)
            if label.startswith(("queryTaskExecutor", "dbPool")):
                summary[label + "Avg"] = round(sum(values) / len(values), 2)
            else:
                # Counters: report the observed delta from first to last sample.
                summary[label + "Delta"] = round(values[-1] - values[0], 2)
        summary["sampleCount"] = len(self.samples)
        return summary


def main() -> None:
    parser = argparse.ArgumentParser(description="Run a load test with Actuator metric sampling.")
    parser.add_argument("--mode", choices=("list", "gateway", "pagination"), default="gateway")
    parser.add_argument("--concurrency", type=int, default=100)
    parser.add_argument("--requests", type=int, default=1000)
    parser.add_argument("--metric", default="active_contract_amount")
    parser.add_argument("--id-mode", choices=("unique", "repeat"), default="unique")
    parser.add_argument("--id-pool", type=int, default=100)
    parser.add_argument("--page", type=int, default=100)
    parser.add_argument("--timeout", type=float, default=30)
    parser.add_argument("--url", default="http://127.0.0.1:8080")
    parser.add_argument("--actuator", default="http://127.0.0.1:8080")
    parser.add_argument("--interval", type=float, default=0.2)
    parser.add_argument("--output", type=Path, required=True,
                        help="report JSON path; parent directories are created")
    args = parser.parse_args()

    command = [
        sys.executable, "-X", "utf8", "tools/load_test.py",
        "--mode", args.mode,
        "--concurrency", str(args.concurrency),
        "--requests", str(args.requests),
        "--url", args.url,
        "--timeout", str(args.timeout),
    ]
    if args.mode == "gateway":
        command += ["--metric", args.metric, "--id-mode", args.id_mode,
                    "--id-pool", str(args.id_pool)]
    if args.mode == "pagination":
        command += ["--page", str(args.page)]

    sampler = Sampler(args.actuator, args.interval)
    sampler.start()
    try:
        result = subprocess.run(command, text=True, encoding="utf-8", capture_output=True)
    finally:
        metrics = sampler.finish()
    if result.returncode != 0:
        raise SystemExit(f"load test failed:\n{result.stdout}\n{result.stderr}")

    report = {
        "command": " ".join(command),
        "loadTest": json.loads(result.stdout),
        "actuator": metrics,
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))
    if result.stderr.strip():
        print(result.stderr.strip(), file=sys.stderr)


if __name__ == "__main__":
    main()
