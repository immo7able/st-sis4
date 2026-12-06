# Prediction — written before any load test of shop-service

**Target:** `shop-service`, a Spring Boot 3.4.1 service. This file was written with AI help
(see [AI_APPENDIX.md](AI_APPENDIX.md)).

**What was measured before writing this, and nothing else:**
- `results/baseline_before_prediction.md`: single-user service times, one request at a
  time, so there's no queueing and nothing about behaviour under load.
- `tools/SleepCheck.java`: how long `Thread.sleep` really takes on this machine.

No load test of any level was run before this file was written.

## 0. The system

| Resource | Size | Role |
|---|---|---|
| Tomcat worker threads | 200 | Every request needs one for its whole duration |
| **HikariCP connection pool** | **6**, `connection-timeout` 1,000 ms → HTTP 503 | Every DB transaction holds one. **The bottleneck** |
| Caffeine cache (`@Cacheable`) | 500 products | A hit returns without any transaction or connection |
| Inventory lock | 1, held during the stock update | Serialises checkouts. About 15–23 ms each, so it saturates at 40+ orders/s; we send at most about 8/s |
| H2 database | 5,000 products in memory | Real SQL, plus simulated query time while the connection is held |

Workload ([locustfile.py](locustfile.py)): 45% browse, 30% view an item (80% of views go to
the 100 most popular products), 10% search, 10% add to cart, 5% buy now (two requests:
add to cart, then order). Think time is uniform 0.5–1.5 s, mean 1.0 s. 100 tasks send 105
requests.

## 1. Service times: what one request really costs

The simulated query times in `application.properties` are 30 ms (list, cart), 15 ms
(product), 120 ms (search) and 30 + 15 ms (order). **Those are not the real service
times.** `tools/SleepCheck.java` shows that on Windows, `Thread.sleep` ends on the next
system timer tick (~15.6 ms). A request starts at a random point between ticks, so every
sleep runs **0–15.6 ms long, about 7.5 ms on average**:

| `sleep(n)` starting at a random point | 15 | 30 | 45 | 120 |
|---|---|---|---|---|
| mean (ms) | 22.5 | 37.2 | 52.7 | 127.4 |

So I use the measured single-user times. For connection hold time, I subtract the ~0.8 ms a
cache hit takes, which is the HTTP and Spring overhead with no DB work at all:

| Request | Client mean at 1 user | Connection held ≈ |
|---|---|---|
| browse (70% plain, 30% by category) | 40.3 / 38.2 → 39.7 | **38.9 ms** |
| view, cache hit | 0.8 | **0** |
| view, cache miss | 27.2 | **26.4 ms** |
| search | 125.3 | **124.5 ms** |
| add to cart | 40.7 | **39.9 ms** |
| order | 57.9 | **57.1 ms** |

## 2. Cache hit ratio

The 100 popular products get 80% of views. Caffeine's W-TinyLFU admission keeps frequently
used entries, so these never leave a 500-entry cache. The remaining 20% of views are spread
over 4,900 products. Rarely-seen products mostly fail to be admitted, or are evicted
quickly, so I count on about 1–2% of tail views hitting.

**Hit ratio ≈ 81%** (miss ratio 19%)

## 3. Server capacity

Connection time per **task**:

| | |
|---|---|
| browse | 0.45 × 38.9 = 17.5 ms |
| view | 0.30 × 0.19 × 26.4 = 1.5 ms |
| search | 0.10 × 124.5 = 12.5 ms |
| add to cart | 0.10 × 39.9 = 4.0 ms |
| buy now | 0.05 × (39.9 + 57.1) = 4.9 ms |
| **total** | **40.3 ms per task** |

Capacity = 6 connections / 0.0403 s = **149 tasks/s = 156 req/s**

Search is 10% of tasks but **31% of connection time**.

## 4. Load per user, and the knee

One loop = 1.0 s think + about 41 ms task time = 1.041 s, so one user sends
**0.96 tasks/s = 1.01 req/s**.

**Knee = 149 / 0.96 = 155 users**

```
Server capacity:   156 req/s  (149 tasks/s)
Per user:          1.01 req/s
Users at the knee: 155
```

## 5. Expected behaviour at each level

The queue forms at the pool. A task makes 0.807 connection acquisitions on average
(0.45 + 0.30 × 0.19 + 0.10 + 0.10 + 0.05 × 2), each holding a connection for about 50 ms.
So the pool can serve about **120 acquisitions/s**.

Above the knee, the closed-loop form of Little's Law gives the mean wait per acquisition:
W = (N / X − 1.0 − 0.041) / 0.807, with X = 149 tasks/s.

| Users | Offered (req/s) | Throughput (req/s) | Mean wait for a connection | `GET /products` p50 | Errors (503) |
|---|---|---|---|---|---|
| 50  | 50  | 50  | ~0      | ~39 ms   | 0 |
| 100 | 101 | 101 | few ms  | ~40 ms   | 0 |
| 130 | 131 | ~130 | ~20 ms | ~45 ms   | 0 |
| 150 | 151 | ~148 | ~60 ms | ~70 ms   | 0 |
| 175 | 176 | ~156 (cap) | ≈ 165 ms | ~200 ms | 0 |
| 200 | 202 | ~156 (cap) | ≈ 375 ms | ~410 ms | 0 |
| 250 | 252 | ~156 (cap) | ≈ 790 ms | ~830 ms | **≈ 1%**, tails beyond 1 s |
| 300 | 303 | ~156 OK + failures | capped at ~1 s | ~1 s | **≈ 6–7%** |
| 400 | 404 | ~156 OK + failures | capped at ~1 s | ~1 s | **≈ 24%** |
| 500 | 505 | ~156 OK + failures | ~1 s, plus Tomcat queueing | > 1 s | **≈ 30–35%** |

**How I got the error rates.** A request can wait at most 1 s for a connection, so a task
takes at most about 0.041 + 0.807 × 1.0 ≈ 0.85 s. Take 400 users: they then attempt
400 / 1.85 ≈ 216 tasks/s, which is 175 acquisitions/s. The pool serves about 120/s, so
about 55/s time out. That's 55 out of about 227 req/s ≈ **24%**.

**Tomcat becomes a second queue at 500 users.** Requests inside the server ≈ users not
thinking ≈ 500 − 270 ≈ 230, which is more than 200 threads. So some requests, **cache hits
included**, wait for a thread before they even reach the pool.

### What I expect to see, beyond the table

1. **Cache hits stay fast above the knee.** `GET /products/[id]` should have a p50 of about
   1 ms even at 300–400 users, because hits never wait for a connection. Its **p95 should be
   high**, because the 19% misses do wait. It's bimodal. At **500 users** even the hits get
   slower: the Tomcat queue.
2. **Overload turns into 503s, not just slowness**, starting around 250 users. It's clearly
   visible from 300.
3. **Throughput of successful requests stays flat at about 156 req/s** above the knee. Locust's
   total req/s *including failures* will keep rising, because a timed-out request still
   counts as a request. Throughput and success are different numbers.
4. **The inventory lock is not a bottleneck.** I expect `/orders` to queue on the pool like
   everything else, not on the lock.

## 6. Where reality might differ

- **JIT and GC.** The run includes a 30 s warm-up, but full GC pauses would show up in p99,
  not p50.
- **Locust on the same machine.** At 300–500 req/s, Locust's single process may reach its
  CPU limit, and it prints a warning when that happens. If it does, the top levels measure
  Locust, not the service.
- **The timer effect under load.** With 6 connections all sleeping, more timer ticks are
  shared. I've assumed each sleep still overshoots by about 7.5 ms on average, but this
  could shift.
- **The hit ratio** could differ from 81% by a few points, depending on how Caffeine admits
  tail products. `/internal/stats` reports the real value.

## 7. The requirement, stated before the run

> With **100 concurrent users** on **`GET /products`** (inside the 45/30/10/10/5 mix):
> p95 under **100 ms**, p99 under **150 ms**, error rate under **0.1%**, sustained for
> **60 s**, on **one Windows 11 desktop (Ryzen 7 7800X3D, 32 GB), Locust on the same
> machine**, with **5,000 products, a 500-entry cache and a 6-connection pool**.

My prediction: **it passes at 100 users** (65% of capacity, p95 about 70–95 ms) and
**fails at 130 users** (84% of capacity). The single-user p95 is already 47 ms, and
searches holding connections for 125 ms mean queues form early.
