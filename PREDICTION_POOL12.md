# Prediction — experiment: connection pool 6 → 12

Written **before** any run with 12 connections. It was written with AI help
(see [AI_APPENDIX.md](AI_APPENDIX.md)).

## What changes

Only the pool size, set at start-up with no rebuild:

```
--spring.datasource.hikari.maximum-pool-size=12 --spring.datasource.hikari.minimum-idle=12
```

The code, data, workload, 1 s timeout, 200 Tomcat threads and machine all stay the same.

**Is the pool creating connections per request?** No. HikariCP opens the connections once at
start-up and lends them out. In the 6-connection run, borrowing one took **0.003 ms** at low
load, so all the cost was waiting once the 6 were busy. More connections means more requests
can hold one at the same time. It doesn't make each one faster.

## Inputs: measured in the 6-connection run, not assumed

| | Value | Source |
|---|---|---|
| Connection hold time | **47 ms** per borrow | 6 / 128 served per s at saturation |
| Borrows per task | **0.78** | 128 served/s ÷ (172 req/s ÷ 1.05) tasks/s |
| Requests per task | 1.05 | workload |
| Per-user rate | 0.96 tasks/s | 1 / (1.0 s think + 0.041 s) |

The hold time shouldn't change with 12 connections. It's a sleep plus a little in-memory H2
work, and 12 threads sleeping at once cost the CPU nothing.

## 1. Capacity

12 / 0.047 s = **255 borrows/s**, which is 255 / 0.78 = **327 tasks/s = ≈ 343 req/s**:
**twice** the 6-connection capacity. The pool's limit scales linearly with its size, as long
as nothing else saturates first.

## 2. Knee

327 / 0.96 = **≈ 340 users** (it was ≈ 175)

## 3. Expected behaviour

| Users | Offered (req/s) | Expected successful req/s | Mean wait for a connection | Errors |
|---|---|---|---|---|
| 100 | 101 | 101 | ~0 | 0 |
| 200 | 202 | ~200 | a few ms | 0 |
| 250 | 252 | ~250 | ~10–20 ms | 0 |
| 300 | 303 | ~295 | ~50 ms | 0 |
| 350 | 353 | ~335 (at the knee) | ~100 ms | 0 |
| 400 | 403 | ~343 (cap) | (400/327 − 1.041) / 0.78 ≈ 230 ms | 0 |
| 500 | 504 | ~343 (cap) | (500/327 − 1.041) / 0.78 ≈ 630 ms | **0–2%** (only tails past 1 s) |

At 500 users, requests inside the server ≈ 500 − 327 ≈ 173, which is **below 200 Tomcat
threads**. So, unlike the 6-connection run, cache hits should stay at about 1–2 ms even at
500 users.

## 4. The requirement (unchanged)

> With **100 concurrent users** on **`GET /products`**: p95 < 100 ms, p99 < 150 ms,
> errors < 0.1%, 60 s, same machine and data.

At 100 users the pool is about 30% busy, so I expect `GET /products` p95 ≈ 47 ms, the
single-user value. That's an **easy pass**. The requirement should now hold up to about
**250 users** (≈ 75% of the knee, the same fraction where it held before) and fail by
**300–350 users**. That's about 2× the 130 users it held for with 6 connections.

## 5. What could stop it from doubling

The 6-connection run never got far enough to show the **next bottleneck**. Candidates:

- **Locust itself.** One Locust process on the same machine sending about 350 req/s may hit
  its CPU limit, and it prints a warning when it does. If that happens, the top levels
  measure Locust, not the service. *I think this is the most likely limit.*
- **The inventory lock.** About 16 checkouts/s × 15–23 ms ≈ 25–37% busy. That's still fine.
- **The CPU** shared by the JVM and Locust. The service's real CPU work is small, so I don't
  expect this.

If measured capacity is clearly below about 330 req/s **without** a Locust CPU warning, then
something other than the pool limits it, and that's the finding.
