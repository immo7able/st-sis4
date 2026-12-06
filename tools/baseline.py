"""
tools/baseline.py - single-user service times, measured BEFORE the load test.

    python tools/baseline.py            (with shop-service running on 127.0.0.1:8000)

One user, no think time, no concurrency: every request gets a free connection, so the
time measured is the service time, i.e. the input the prediction needs. It first sends
300 warm-up requests (JIT), then 60 timed requests per endpoint.
Writes results/baseline.md.
"""
import os
import random
import statistics
import time
import uuid

import requests

BASE = "http://127.0.0.1:8000"
N = 60
s = requests.Session()
s.headers["X-User-Id"] = "baseline-" + uuid.uuid4().hex[:8]


def call(method, path, **kw):
    r = s.request(method, BASE + path, **kw)
    r.raise_for_status()
    return r


# -- warm-up --------------------------------------------------------------
for i in range(300):
    call("GET", f"/products?page={i % 250 + 1}")
    call("GET", f"/products/{i % 100 + 1}")

cases = {
    "GET /products":             lambda: call("GET", f"/products?page={random.randint(1, 250)}"),
    "GET /products?category":    lambda: call("GET", f"/products?page=1&category=saws"),
    "GET /products/[id] (hit)":  lambda: call("GET", f"/products/{random.randint(1, 100)}"),
    "GET /products/[id] (miss)": None,   # special-cased below: ids never requested before
    "GET /search":               lambda: call("GET", f"/search?q={random.choice(['drill', 'saw', 'model 12'])}"),
    "POST /cart":                lambda: call("POST", "/cart", json={"productId": random.randint(1, 5000), "quantity": 1}),
    "POST /orders (after cart)": None,   # special-cased below
}

miss_ids = iter(range(4000, 5001))
rows = []
for name, fn in cases.items():
    times = []
    for _ in range(N):
        if name.endswith("(miss)"):
            pid = next(miss_ids)
            t0 = time.perf_counter(); call("GET", f"/products/{pid}"); t = time.perf_counter() - t0
        elif name.startswith("POST /orders"):
            call("POST", "/cart", json={"productId": random.randint(1, 5000), "quantity": 1})
            t0 = time.perf_counter(); call("POST", "/orders"); t = time.perf_counter() - t0
        else:
            t0 = time.perf_counter(); fn(); t = time.perf_counter() - t0
        times.append(t * 1000)
    times.sort()
    rows.append((name, statistics.median(times), times[int(N * 0.95)], statistics.mean(times)))

out = ["# Single-user baseline (tools/baseline.py)", "",
       f"{N} sequential requests per row, after 600 warm-up requests. Times in ms, measured by the client.", "",
       "| Request | p50 | p95 | mean |", "|---|---|---|---|"]
out += [f"| {n} | {p50:.1f} | {p95:.1f} | {m:.1f} |" for n, p50, p95, m in rows]
os.makedirs("results", exist_ok=True)
with open("results/baseline.md", "w", encoding="utf-8") as f:
    f.write("\n".join(out) + "\n")
print("\n".join(out))
