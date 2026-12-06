# SIS 4 — Performance test report

**Student:** Akhmad Abuallaban · Software Testing and Debugging · KBTU 2026 · 5 December 2026

**Summary.** The service is limited by its 6-connection pool. It completes about
**128 connections/s, or ≈ 172–175 successful req/s**, and the knee is at **≈ 175 users**.
I predicted 156 req/s and 155 users: **11% too pessimistic**. The cause is a measurement
artefact in my own single-user baseline, explained in §6. The latency requirement passes at
100 and 130 users and fails at 150, **before** the throughput knee. Above about 250 users,
overload turns into HTTP 503s, reaching 26% of requests at 500 users. **Experiment (§9):**
doubling the pool to 12 connections doubled capacity to **≈ 346 req/s**, moved the knee to
**≈ 350 users**, and made the requirement hold up to 300 users, as predicted to within a few
percent.

---

## 1. Target

[`shop-service/`](shop-service/) is a small shop API built for this test. It's Spring Boot
3.4.1 on Java 21, running locally on `127.0.0.1:8000`.

```
client ─► Tomcat (200 threads)
            ├─ GET /products/{id} ─► Caffeine cache (500 products) ─ hit: no DB at all
            └─ everything else ───► HikariCP (6 connections, 1 s timeout → HTTP 503)
                                      └─ H2 in memory: 5,000 products, carts, orders
                                         checkout also takes one JVM-wide inventory lock
```

Each DB operation runs real SQL, then sleeps **while holding its connection** to simulate a
slow query: 30 ms list, 15 ms product, **120 ms search (deliberately slow)**, 30 ms cart,
30 + 15 ms order. The pool runs out, as it would in a real service. It's my own app, built for this test: a
real thread pool, a real connection pool with a timeout, a cache, five endpoints with
different costs, writes and a lock.

## 2. Workload model

| Task | Share | Requests |
|---|---|---|
| browse `GET /products?page=1..250` (30% also filter by category) | 45% | 1 |
| view `GET /products/{id}`: 80% of views go to the 100 most popular products | 30% | 1 |
| search `GET /search?q=` | 10% | 1 |
| add to cart `POST /cart` | 10% | 1 |
| buy now `POST /cart` then `POST /orders` | 5% | 2 |

Think time is uniform 0.5–1.5 s, mean 1.0 s. It's a closed model: a fixed number of users,
each waiting for its response before thinking again.

**Where the mix came from:** I assumed it. There are no analytics for a practice service. It
follows a common catalogue pattern: browse a lot, view some items, search sometimes, buy
rarely. The 80/20 popularity split is the usual Pareto assumption, chosen so that the cache
matters.

## 3. Performance requirement

Stated in [PREDICTION.md](PREDICTION.md) before any load test:

> With **100 concurrent users** on **`GET /products`** (inside the 45/30/10/10/5 mix):
> p95 under **100 ms**, p99 under **150 ms**, error rate under **0.1%**, sustained for
> **60 s**, on **one Windows 11 desktop (Ryzen 7 7800X3D, 32 GB), Locust on the same
> machine**, with **5,000 products, a 500-entry cache and a 6-connection pool**.

**Verdict: passes.** At 100 users, `GET /products` had p95 **60 ms**, p99 **79 ms** and
0.00% errors over about 86 s of steady state (3,757 requests). It also passes at 130 users (p95 79 ms,
p99 120 ms). **It fails at 150 users**, where p95 is 110 ms.

## 4. Conditions

| | |
|---|---|
| Machine | AMD Ryzen 7 7800X3D (8 cores / 16 threads), 32 GB RAM, Windows 11 Pro |
| Software | Java 21.0.3 HotSpot, Spring Boot 3.4.1 (Tomcat, HikariCP, H2, Caffeine), Python 3.15.2, Locust 2.48.0 |
| Placement | Locust and the service **on the same machine**, over `127.0.0.1`. Locust never logged a CPU warning |
| Data | 5,000 products (fixed seed) in H2 in memory. Carts and orders grow during the run |
| Load profile | Closed model, 10 levels: 50, 100, 130, 150, 175, 200, 250, 300, 400, 500 users; spawn rate 25 users/s |
| Duration | 90 s per level. Locust stats reset once all users had spawned, so each level covers 70–88 s of steady state |
| Order of runs | Single-user baseline, a 30 s warm-up at 50 users, then 50→250. 250 was stopped by a script bug (§7), and 250→500 ran in a second session with its own warm-up |

The raw record is in [results/environment.txt](results/environment.txt). Every level has its
own Locust CSV and HTML report, and a server-side `u<N>_server.json`, in `results/`.

## 5. Results

All numbers come from [summarize.py](summarize.py), read straight from Locust's
`*_stats.csv` and the service's `/internal/stats`. The full tables, per endpoint, are in
[results/summary.md](results/summary.md). Times are in ms.

"Offered" is what the users would send if nothing queued:
users × 1.05 / (1.0 s think + 0.041 s task time). "Throughput" is every response Locust
received, including 503s. **"Successful" is throughput minus failures.** Above 250 users
those are different numbers.

### All requests (Locust's aggregate over every sample at that level)

| Users | Offered (req/s) | Throughput (req/s) | Successful (req/s) | p50 | p95 | p99 | Error rate | mean |
|---|---|---|---|---|---|---|---|---|
| 50  | 50  | 50.2  | 50.2  | 32   | 130  | 130  | 0.00%  | 38  |
| 100 | 101 | 101.2 | 101.2 | 32   | 130  | 140  | 0.00%  | 39  |
| 130 | 131 | 129.6 | 129.6 | 46   | 130  | 160  | 0.00%  | 46  |
| 150 | 151 | 147.7 | 147.7 | 47   | 140  | 190  | 0.00%  | 53  |
| 175 | 177 | 166.5 | 166.5 | 80   | 230  | 290  | 0.00%  | 92  |
| 200 | 202 | 171.8 | **171.8** | 230  | 430  | 530  | 0.00%  | 210 |
| 250 | 252 | 175.2 | **174.9** | 580  | 760  | 830  | 0.16%  | 473 |
| 300 | 303 | 178.2 | **174.2** | 930  | 1000 | 1100 | 2.27%  | 724 |
| 400 | 403 | 229.1 | 187.0 | 1000 | 1100 | 1100 | **18.40%** | 774 |
| 500 | 504 | 263.9 | 194.2 | 1200 | 1300 | 1300 | **26.40%** | 920 |

### `GET /products`, the operation in the requirement

| Users | p50 | p95 | p99 | Error rate |
|---|---|---|---|---|
| 50  | 32  | 47  | 48  | 0.00% |
| **100** | 33 | **60** | **79** | 0.00% |
| 130 | 46  | 79  | 120 | 0.00% |
| 150 | 48  | 110 | 140 | 0.00% |
| 175 | 95  | 220 | 280 | 0.00% |
| 200 | 250 | 420 | 510 | 0.00% |
| 300 | 950 | 1000 | 1000 | 2.58% |
| 500 | 1200 | 1300 | 1300 | 33.58% |

### `GET /products/[id]`: cache hits vs everything else

| Users | p50 | p95 | p99 | Error rate |
|---|---|---|---|---|
| 50  | 1   | 31   | 32   | 0.00% |
| 200 | 2   | 310  | 400  | 0.00% |
| 300 | 2   | 980  | 1000 | 0.62% |
| 400 | 2   | 1000 | 1000 | 4.62% |
| 500 | **170** | 1200 | 1200 | 6.45% |

### Server side (`/internal/stats`, whole level including ramp-up)

| Users | Cache hit ratio | Mean wait for a connection | Pool timeouts | **Connections served/s** | Peak waiting | Peak busy Tomcat threads |
|---|---|---|---|---|---|---|
| 50  | 80.4% | 0.8   | 0    | 38.1  | 15  | 21  |
| 100 | 82.7% | 3.3   | 0    | 75.9  | 15  | 21  |
| 150 | 82.5% | 20.2  | 0    | 109.2 | 17  | 23  |
| 175 | 82.5% | 71.4  | 0    | 122.4 | 39  | 45  |
| 200 | 81.0% | 215.7 | 0    | **127.5** | 69  | 75  |
| 250 | 81.9% | 539.3 | 23   | **128.2** | 105 | 111 |
| 300 | 81.3% | 835.6 | 321  | **127.2** | 149 | 155 |
| 400 | 82.7% | 919.6 | 3174 | **126.9** | 194 | **200** |
| 500 | 81.5% | 910.8 | 5199 | **126.9** | 194 | **200** |

The inventory lock never mattered: the mean wait for it was 0.7–1.7 ms per order at every
level.

### Reading the numbers

- **The bottleneck, measured directly.** Connections served per second climb with load and
  then stay at **127–128/s from 200 users to 500**. Over the same range, mean waiting time grows 4× (216 → 911 ms)
  and timeouts go from 0 to 5,199. Nothing else saturates first: Tomcat threads peak at 75 at 200
  users, and the lock wait is about 1 ms.
- **The knee.** Throughput tracks offered load to within 2% up to 150 users. At 175 it
  delivers 94% of what's offered, at 200 85%. From 200 on, successful throughput is flat at
  172–175 req/s while offered load more than doubles. The knee is **≈ 175 users**. Little's
  Law agrees: 172 req/s ÷ 1.05 = 164 tasks/s, divided by 0.96 tasks/s per user, gives
  **171 users**.
- **The aggregate p95 is 130 ms at low load, and that's the workload, not trouble.** 10% of
  requests are searches taking about 127 ms, so the aggregate p95 lands on them. That's why
  the requirement targets `GET /products`, whose p95 shows the queue forming:
  47 → 60 → 79 → 110 ms.
- **Throughput ≠ success.** At 500 users Locust counts 264 req/s, but 70/s of them are 503s.
  Successful req/s still *rises* from 174 to 194 above 300 users, even though the pool
  serves a flat 127/s. The extra successes are **cache hits, which need no connection**: a
  user whose request failed fast loops again sooner, and some of those loops are hits.
- **Cache hits stay fast until Tomcat fills up.** A cached `GET /products/{id}` has a p50 of
  1–2 ms from 50 to 400 users, while `GET /products` waits a full second. Its p95 is high
  because the ~18% of views that miss do wait for a connection. At **500 users** even hits
  slow down, with a p50 of 170 ms: all **200 Tomcat threads** are busy, mostly with requests
  waiting for a connection, so hits queue for a thread before reaching the cache.
- **Overload turns into errors at the timeout.** Pool timeouts start at 250 users, where the
  mean wait is 539 ms and the tail passes 1 s. From 300 users the mean wait sits just under
  the 1,000 ms timeout, and p95/p99 sit at about 1,000–1,300 ms. The timeout is what bounds
  the latency.

## 6. Prediction vs measurement

The prediction was written before any load ran against this service.

| | Predicted | Measured | |
|---|---|---|---|
| Bottleneck | the 6-connection pool | pool: served/s flat at 127–128 | ✅ |
| Cache hit ratio | ≈ 81% | 80.4–82.7% | ✅ |
| **Capacity** | **156 req/s** (120 connections/s) | **172–175 req/s** (128 connections/s) | ❌ 11% low |
| Knee | 155 users | ≈ 175 users | ❌ follows from capacity |
| Requirement at 100 users | passes, p95 70–95 ms | passes, p95 60 ms | ✅ better than predicted |
| Requirement at 130 users | fails | **passes** (p95 79, p99 120) | ❌ |
| First 503s | ≈ 250 users, ≈ 1% | 250 users, 0.16% | ✅ onset, ❌ size |
| Errors at 300 / 400 / 500 | 6–7% / 24% / 30–35% | 2.3% / 18.4% / 26.4% | ❌ all too high |
| Cache hits fast above the knee | p50 ≈ 1 ms | 1–2 ms up to 400 users | ✅ |
| Tomcat queue at 500 users | hits slow down | hit p50 1 → 170 ms, 200/200 threads busy | ✅ |
| Lock not a bottleneck | yes | ≤ 1.7 ms wait per order | ✅ |

**The model was right and one input was wrong.** Every ❌ follows from the capacity being
11% higher than predicted. Plug the *measured* capacity (164 tasks/s) into the same
formulas:
- **Mean wait at 200 users:** (200 / 164 − 1.041) / 0.807 = **225 ms**, against **216 ms**
  measured.
- **Errors at 400 users:** 216 tasks/s attempted means 175 connection attempts/s against
  128/s served, so about 47 failures/s out of 227 req/s ≈ **21%**, against **18.4%**
  measured.

### Why the capacity was underestimated: my baseline was phase-locked to the timer

The simulated query time is a `Thread.sleep`. On Windows, a sleep wakes on the next system
timer tick, every ~15.6 ms. I found this during the work and measured it with
[tools/SleepCheck.java](tools/SleepCheck.java). The prediction used it, but I applied it to
the wrong baseline:

1. To get service times, I measured **one user sending requests back to back**
   ([results/baseline_before_prediction.md](results/baseline_before_prediction.md)). Each
   request starts about 1–2 ms after the previous one's sleep ended, which means **just
   after a tick**. A 30 ms sleep starting 1.5 ms after a tick must wait for the third tick,
   about 46.9 ms. That's why the baseline `GET /products` p50 was **45.7 ms**.
2. Under load, requests arrive at **random points between ticks**. SleepCheck case C shows
   that a random-phase `sleep(30)` averages **37.2 ms**, often ending on the second tick
   (31 ms). Under load at 50 users, `GET /products` had a p50 of **32 ms**, not 45.7.
3. So the baseline overstated connection hold time. Measured at saturation, it's
   6 connections / 128 per s = **47 ms per connection**, against the **49.9 ms** I derived
   from the baseline. That's the 7% gap in connections/s. The rest of the 11% gap in req/s
   comes from slightly more requests per connection: a hit ratio nearer 82% than 81%.

The general lesson is that **a single-user baseline isn't automatically the service time
under load.** Here, the one-at-a-time pattern itself changed the timing. In a real service
the same effect comes from warm caches, connection reuse or batching, which behave
differently when requests arrive alone than when they arrive concurrently.

The other ❌, the requirement passing at 130 users, has the same cause. At the real capacity,
130 users is 76% of the knee, not 84%.

## 7. Limits of this test

- **Repeatability: two runs, not three.** On 6 December the whole 6-connection test was run a
  second time with identical settings
  ([results-rerun-pool6/](results-rerun-pool6/), side by side in
  [comparison.md](comparison.md)). **Throughput repeats closely, but the tails less so:**

  | Users | Successful req/s, run 1 / run 2 | Error rate | `GET /products` p95 |
  |---|---|---|---|
  | 100 | 101.2 / 99.9  | 0% / 0%           | **60 / 49** |
  | 200 | 171.8 / 172.9 | 0% / 0%           | 420 / 380 |
  | 300 | 174.2 / 175.5 | 2.27% / 2.03%     | 1000 / 1000 |
  | 500 | 194.2 / 196.0 | 26.40% / 26.20%   | 1300 / 1200 |

  Throughput and error rate agree within about 1%. The p95 values differ by up to 20%. A
  p95 from a single 90 s run is about ±10–20% here, so 60 ms against a 100 ms limit is a
  safe pass, but differences smaller than that between levels mean nothing.
- **Locust rounds response times above 100 ms** to 2 significant figures (for example 130
  or 1,000).
- **Two sessions.** 50–200 users and 250–500 users ran in different service processes, each
  with a fresh database, a 30 s warm-up at 50 users, and the same build and settings. The
  first session stopped at 250 because Locust exits with code 1 when *any* request fails,
  and my script took that for a crash. That 250 run was deleted and repeated in the second
  session. It's recorded in `results/environment.txt` and both run logs.
- **Server-side stats cover the whole level, including ramp-up.** Locust's percentiles
  cover only the steady state.
- **Locust shutdown race.** Eight times, the stats-history writer fired once after its file
  closed ("I/O operation on closed file"). That affects only the last row of
  `*_stats_history.csv`. The `*_stats.csv` files used here are complete.
- **The load generator shares the CPU.** Locust never printed its CPU warning, but I
  didn't measure CPU myself.
- **No percentiles are averaged across runs or endpoints.** "All requests" rows are Locust's
  own percentile over all samples at that level.

## 8. Conclusion

**The knee is at about 175 users, or 172–175 successful req/s,** and the 6-connection
HikariCP pool is the cause: it serves 128 connections/s and not one more. **The latency
requirement fails at 150 users, about 15% before the knee.** Capacity planned from the
throughput curve alone would promise more users than the SLA allows.

**What I'd investigate next if this were a real system:**

1. **Search is 10% of requests but about 31% of connection time.** Move it off the shared
   pool: a separate small pool, a cache for common terms, or a proper search index. Then
   rerun, and check that `GET /products` p95 at 150 users drops back under 100 ms.
2. **Raise the pool. Done: see §9.** 12 connections doubled capacity and pushed the knee
   from about 175 to about 350 users. With a real database, the next question is whether
   the database can take 12 concurrent connections (its CPU, locks and I/O). H2 in memory
   can, so this test can't answer that.
3. **Decide what overload should look like.** At 500 users, a quarter of requests wait a
   full second and then fail, and all 200 Tomcat threads are stuck waiting, which also slows
   requests that need no database. A shorter pool timeout or request rate limiting would
   reject excess load in milliseconds instead of after 1 s, and keep threads free for cache
   hits.
4. **Re-baseline under light concurrent load, not one request at a time,** and repeat each
   level three times, with Locust on a second machine.

## 9. Experiment: connection pool 6 → 12

**Question.** The pool is the bottleneck. Does a bigger pool help, and by how much?

**First, a common misunderstanding.** Does the service open a new database connection per
request? No. HikariCP opens its connections **once, at start-up**, and lends them to
requests. At low load, borrowing one took **0.003 ms**. All the cost was *waiting* for a free
connection once all 6 were busy. A bigger pool doesn't make a request faster. It lets more
requests hold a connection at the same time.

**Change.** Only `maximum-pool-size` and `minimum-idle`, set from 6 to 12 at start-up with no
rebuild (`run_tests.ps1 -PoolSize 12`). Code, data, workload, 1 s timeout, 200 Tomcat threads
and machine are unchanged. 8 levels from 100 to 500 users, 90 s each, results in
[results-pool12/](results-pool12/).

**Prediction** ([PREDICTION_POOL12.md](PREDICTION_POOL12.md), written before
the run): hold time stays about 47 ms, so 12 / 0.047 = 255 connections/s ≈
**343 req/s**, and the knee is about **340 users**.

### Results (from [comparison.md](comparison.md), generated by `compare.py`)

| Users | Successful req/s, pool 6 → 12 | Error rate, 6 → 12 | `GET /products` p95, 6 → 12 | p99, 6 → 12 | Mean wait for a connection, 6 → 12 |
|---|---|---|---|---|---|
| 100 | 101.2 → 101.4 | 0% → 0%         | 60 → **46**     | 79 → 47     | 3 → 0 ms |
| 150 | 147.7 → 150.6 | 0% → 0%         | **110 → 47**    | 140 → 48    | 20 → 0 ms |
| 200 | 171.8 → 201.8 | 0% → 0%         | 420 → **47**    | 510 → 49    | 216 → 1 ms |
| 250 | 174.9 → 251.6 | 0.16% → 0%      | 760 → 49        | 820 → 64    | 539 → 3 ms |
| 300 | 174.2 → 299.4 | 2.27% → 0%      | 1000 → **78**   | 1000 → 110  | 836 → 10 ms |
| 350 | – → 339.8     | – → 0%          | – → **150**     | – → 200     | – → 42 ms |
| 400 | 187.0 → **346.6** | 18.40% → 0% | 1000 → 350      | 1000 → 390  | 920 → 189 ms |
| 500 | 194.2 → **345.0** | 26.40% → 0.29% | 1300 → 750   | 1300 → 810  | 911 → 515 ms |

Connections served per second: pool 6 flat at **127–128/s**; pool 12 climbs to **241.6/s** at
350 users and stays flat at **246–247/s** at 400 and 500.

### Prediction vs measurement

| | Predicted | Measured | |
|---|---|---|---|
| Capacity | ≈ 343 req/s | **345–347 req/s** (400 and 500 users) | ✅ within 1% |
| Connections/s | 255 | 246–247 | ✅ 3.5% lower |
| Knee | ≈ 340 users | ≈ 350 users: 340 of 353 req/s offered at 350, flat after | ✅ |
| Errors at 500 users | 0–2% | 0.29% | ✅ |
| Mean wait at 400 / 500 users | ≈ 230 / 630 ms | 189 / 515 ms | ✅ same shape, about 20% lower |
| Cache hits fast at 500 users | p50 1–2 ms | 2 ms | ✅ |
| Requirement holds up to | ≈ 250 users, fails by 300–350 | **passes at 300** (p95 78, p99 110), **fails at 350** (p95 150) | ✅ a bit better |
| Next bottleneck | probably Locust's CPU | **still the pool.** Locust never warned, and served/s is flat at 2× the old value | ❌ |

**This time the prediction was close,** because it used the hold time measured under load
(47 ms) instead of a single-user baseline. That's the lesson from §6 applied. The small
remaining gap, 246 connections/s instead of 255, means each connection is held for about
48.8 ms instead of 47 (12 / 246). The likely cause is that more concurrent work (twice the
checkouts competing for the inventory lock, more threads sharing H2) adds about 2 ms to each
hold. I didn't measure this separately.

**Where it's still not perfect.** At 500 users the Tomcat thread peak reached 200 for a
moment, against the predicted about 173 requests in flight. The *average* is below 200,
which is why cache hits stayed at 2 ms, but brief bursts already fill all threads. Above
about 550 users, the thread pool would become the second queue, as it did at 500 users
with 6 connections.

### What this means

- **The pool really was the limit, and it scales linearly here.** Double the connections,
  double the capacity (128 → 246 connections/s, 175 → 346 req/s), with no other limit
  reached up to 500 users.
- **The requirement now holds for 300 users instead of 130**, a 2.3× improvement, and the
  service stays error-free up to 400 users instead of 200.
- **It only works because the "database" is cheap.** H2 in memory spends almost no CPU per
  query, so 12 concurrent queries cost no more than 6. With a real database, more
  connections means more concurrent queries *inside the database*. Past the database's own
  limit (CPU cores, disk, row locks), a bigger pool only moves the queue from Hikari into the
  database, often making things worse. So the real-world recommendation is: raise the pool
  **and** load-test against the real database, watching its CPU and lock waits. The search
  fix from §8.1 is still worth doing: it saves 31% of connection time at any pool size.
