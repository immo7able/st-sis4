# SIS 4 — Simple performance test

Software Testing and Debugging · KBTU 2026

A load test of a small Spring Boot shop API (`shop-service`) with Locust, at ten load
levels, plus a prediction made before the run and a report on how close it came.

**Everything runs on `127.0.0.1`.** The service binds to localhost only. Do not point the
locustfile at any system you don't own.

**Start with [REPORT.md](REPORT.md).**

| Path | What it is |
|---|---|
| [shop-service/](shop-service/) | The system under test: Spring Boot 3.4.1, Tomcat, HikariCP, H2, Caffeine |
| [locustfile.py](locustfile.py) | The workload model: 45% browse, 30% view, 10% search, 10% cart, 5% buy |
| [PREDICTION.md](PREDICTION.md) | Prediction and requirement, written **before** the first load run |
| [run_tests.ps1](run_tests.ps1) | Windows: builds, starts the service, runs the baseline and every load level, stops it |
| [run_tests.sh](run_tests.sh) | The same for macOS / Linux |
| [summarize.py](summarize.py) | Builds the results tables straight from Locust's CSVs and the server's stats |
| [tools/baseline.py](tools/baseline.py) | Single-user service times, measured before the load |
| [tools/SleepCheck.java](tools/SleepCheck.java) | Measures `Thread.sleep` precision on this machine (see the report) |
| [PREDICTION_POOL12.md](PREDICTION_POOL12.md) | Prediction for the pool experiment (6 → 12 connections), written before it ran |
| [compare.py](compare.py) → [comparison.md](comparison.md) | Side-by-side tables: pool 6, pool 6 rerun, pool 12 |
| [REPORT.md](REPORT.md) | **The report.** §9 is the pool experiment |
| [AI_APPENDIX.md](AI_APPENDIX.md) | AI disclosure |
| `results/` | Main run (pool 6): raw Locust CSVs and HTML reports per level, server stats JSON, `environment.txt`, `summary.md`, logs |
| `results-rerun-pool6/` | The same test repeated a day later, to check repeatability |
| `results-pool12/` | The pool experiment: 12 connections |

## The system under test

```
client ─► Tomcat (200 threads)
            ├─ GET /products/{id} ─► Caffeine cache (500 products) ─ hit: no DB at all
            └─ everything else ───► HikariCP (6 connections, 1 s timeout → HTTP 503)
                                      └─ H2 in memory: 5,000 products, carts, orders
                                         checkout also takes one JVM-wide inventory lock
```

| Endpoint | What it does | Simulated query time |
|---|---|---|
| `GET /products?page=&category=` | One page of 20, optionally filtered | 30 ms |
| `GET /products/{id}` | One product, cached | 15 ms on a miss, none on a hit |
| `GET /search?q=` | `LIKE` scan, **deliberately slow** | 120 ms |
| `POST /cart` (`X-User-Id` header, `{"productId":N,"quantity":N}`) | Add to cart | 30 ms |
| `POST /orders` (`X-User-Id` header) | Checkout: order rows + stock update under a lock | 30 + 15 ms |
| `GET /internal/stats`, `POST /internal/stats/reset` | Pool waits, timeouts, cache hit ratio, peaks | — |
| `GET /actuator/health`, `/actuator/metrics` | Spring Boot Actuator | — |

The simulated time is a `Thread.sleep` **while the DB connection is held**, so the pool is
what runs out, as in most real services. On Windows the real time is longer; the report
explains why.

Every setting can be changed at start-up without rebuilding, e.g.
`java -jar shop-service/target/shop-service.jar --spring.datasource.hikari.maximum-pool-size=12`.
See [application.properties](shop-service/src/main/resources/application.properties).

## Requirements

- Windows 10/11 with PowerShell, **or macOS / Linux with bash** (see [On macOS](#on-macos-or-linux))
- **JDK 17 or newer** (tested with 21.0.3). Maven is **not** needed: `shop-service/mvnw.cmd`
  downloads it.
- **Python 3.10 or newer** (tested with 3.15.2) and Locust: `python -m pip install locust`
  (tested with 2.48.0)
- An internet connection for the first build (Maven Central)

## Run the whole test (about 18 minutes)

```powershell
powershell -ExecutionPolicy Bypass -File run_tests.ps1
```

The script:
1. Builds `shop-service` with the Maven wrapper if the jar is missing.
2. Writes the machine and software details to `results/environment.txt`.
3. Starts the service.
4. Runs the single-user baseline (`results/baseline.md`).
5. Runs an unrecorded 30 s warm-up at 50 users.
6. Runs Locust headless at 50, 100, 130, 150, 175, 200, 250, 300, 400 and 500 users: spawn
   rate 25 users/s, 90 s per level, Locust stats reset once every user is spawned, and the
   server stats saved after every level.
7. Stops the service, which also happens if a run fails.
8. Builds `results/summary.md`.

To run other levels (keep the quotes):

```powershell
powershell -ExecutionPolicy Bypass -File run_tests.ps1 -Levels "160,170" -SkipBaseline
```

### The pool experiment (12 connections, about 14 minutes)

```powershell
powershell -ExecutionPolicy Bypass -File run_tests.ps1 -PoolSize 12 -Results results-pool12 -SkipBaseline -Levels "100,150,200,250,300,350,400,500"
```
```powershell
python compare.py
```

On macOS: `POOL_SIZE=12 RESULTS=results-pool12 SKIP_BASELINE=1 LEVELS="100 150 200 250 300 350 400 500" ./run_tests.sh`

## Run it by hand, with the Locust web UI

Terminal 1:
```powershell
cd shop-service
.\mvnw.cmd package -DskipTests
java -jar target\shop-service.jar
```
Terminal 2:
```powershell
python -m locust -f locustfile.py --host http://127.0.0.1:8000
```
Open http://localhost:8089. **Stop both when you're done.**

If Java fails at start-up with `Unable to establish loopback connection`, add
`"-Djdk.net.unixdomain.tmpdir=<some folder you own>"` before `-jar`. The run script already
does this.

## On macOS (or Linux)

`run_tests.ps1` uses Windows-only commands, so macOS uses
[run_tests.sh](run_tests.sh), which runs the same steps and writes the same files.

**1. Install the tools** (with [Homebrew](https://brew.sh)):

```bash
brew install openjdk@21 python
python3 -m pip install locust
```

If `java -version` doesn't find Homebrew's JDK, follow the `brew info openjdk@21` note to put
it on your `PATH` (usually
`export PATH="$(brew --prefix openjdk@21)/bin:$PATH"`).

**2. Run the whole test** (about 18 minutes):

```bash
cd perf-sis4
chmod +x run_tests.sh shop-service/mvnw
./run_tests.sh
```

Other levels, or without the baseline:

```bash
LEVELS="160 170" SKIP_BASELINE=1 ./run_tests.sh
```

**Or run it by hand, with the Locust web UI.**

Terminal 1:
```bash
cd shop-service
./mvnw package -DskipTests
java -jar target/shop-service.jar
```
Terminal 2:
```bash
python3 -m locust -f locustfile.py --host http://127.0.0.1:8000
```
Open http://localhost:8089. **Stop both with Ctrl+C when you're done.**

**Expect different numbers on a Mac.** The recorded results come from Windows, where
`Thread.sleep` is rounded up to a ~15.6 ms timer tick (see REPORT.md §6). macOS sleeps much
more precisely, so the simulated queries are shorter and capacity will be higher, roughly
6 connections / ~42 ms per connection instead of / ~47 ms. Run
`java tools/SleepCheck.java` on the Mac to see its real sleep times, and record its own
conditions (`run_tests.sh` writes them to `results/environment.txt`).

## Conditions of the recorded run

The exact values are in [results/environment.txt](results/environment.txt):

- **Machine:** AMD Ryzen 7 7800X3D (8 cores / 16 threads), 32 GB RAM, Windows 11 Pro.
  Locust and the service run **on the same machine**.
- **Software:** Java 21.0.3 (HotSpot), Spring Boot 3.4.1, Python 3.15.2, Locust 2.48.0.
- **Data:** 5,000 generated products (fixed seed 42) in H2 in memory. Carts and orders grow
  during the run.
- **Load profile:** closed model, 10 levels from 50 to 500 users, 25 users/s spawn rate,
  0.5–1.5 s think time, 45/30/10/10/5 mix, 80/20 product popularity.
- **Duration:** 90 s per level. Locust stats are reset after ramp-up, so each level covers
  70–88 s of steady state.
