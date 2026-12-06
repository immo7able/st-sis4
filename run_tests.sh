#!/usr/bin/env bash
# run_tests.sh - macOS / Linux version of run_tests.ps1. Same steps, same output files.
#
#   chmod +x run_tests.sh
#   ./run_tests.sh                       # all levels
#   LEVELS="160 170" SKIP_BASELINE=1 ./run_tests.sh
#
# 1. builds shop-service (Maven wrapper) if the jar is missing
# 2. records the machine and software in "$RESULTS/environment.txt"
# 3. starts shop-service on 127.0.0.1:8000
# 4. single-user baseline (tools/baseline.py)
# 5. warm-up: 50 users for 30 s, not recorded
# 6. per level: reset /internal/stats, run Locust, save /internal/stats -> results/u<N>_server.json
# 7. stops the service (also on Ctrl+C or failure), then builds results/summary.md

set -euo pipefail

LEVELS="${LEVELS:-50 100 130 150 175 200 250 300 400 500}"
SPAWN_RATE="${SPAWN_RATE:-25}"
RUN_TIME="${RUN_TIME:-90s}"
SKIP_BASELINE="${SKIP_BASELINE:-0}"
PYTHON="${PYTHON:-python3}"
POOL_SIZE="${POOL_SIZE:-6}"          # experiments: POOL_SIZE=12 RESULTS=results-pool12
RESULTS="${RESULTS:-results}"
BASE="http://127.0.0.1:8000"
JAR="shop-service/target/shop-service.jar"

cd "$(dirname "$0")"
mkdir -p "$RESULTS"

if lsof -nP -iTCP:8000 -sTCP:LISTEN >/dev/null 2>&1; then
    echo "port 8000 is already in use - stop whatever is running there first" >&2
    exit 1
fi

# --- build if needed ---
if [ ! -f "$JAR" ]; then
    (cd shop-service && chmod +x mvnw && ./mvnw -q -B package -DskipTests)
fi

# --- record the conditions next to the numbers ---
if [ "$(uname)" = "Darwin" ]; then
    CPU="$(sysctl -n machdep.cpu.brand_string)"
    RAM="$(( $(sysctl -n hw.memsize) / 1073741824 )) GB"
    OS="macOS $(sw_vers -productVersion)"
else
    CPU="$(grep -m1 'model name' /proc/cpuinfo | cut -d: -f2 | sed 's/^ //')"
    RAM="$(( $(grep MemTotal /proc/meminfo | awk '{print $2}') / 1048576 )) GB"
    OS="$(uname -sr)"
fi
{
    echo ""
    echo "--- run ---"
    echo "date:        $(date '+%Y-%m-%d %H:%M:%S %z')"
    echo "cpu:         $CPU"
    echo "ram:         $RAM"
    echo "os:          $OS"
    echo "java:        $(java -version 2>&1 | head -n1)"
    echo "python:      $($PYTHON --version)"
    echo "locust:      $($PYTHON -m locust --version)"
    echo "target:      shop-service (Spring Boot 3.4.1, application.properties defaults, hikari.maximum-pool-size=$POOL_SIZE) on 127.0.0.1:8000, same machine as Locust"
    echo "levels:      $LEVELS users"
    echo "spawn rate:  $SPAWN_RATE users/s"
    echo "run time:    $RUN_TIME per level, stats reset after ramp-up; 30 s unrecorded warm-up at 50 users"
} | tee -a "$RESULTS/environment.txt"

# --- start the service, and make sure it stops whatever happens ---
java -jar "$JAR" --spring.datasource.hikari.maximum-pool-size="$POOL_SIZE" \
    --spring.datasource.hikari.minimum-idle="$POOL_SIZE" \
    > "$RESULTS/service_stdout.txt" 2> "$RESULTS/service_stderr.txt" &
SERVICE_PID=$!
cleanup() { kill "$SERVICE_PID" 2>/dev/null || true; wait "$SERVICE_PID" 2>/dev/null || true; }
trap cleanup EXIT

for _ in $(seq 1 120); do
    curl -sf "$BASE/actuator/health" >/dev/null && break
    sleep 0.5
done
curl -sf "$BASE/actuator/health" >/dev/null || { echo "shop-service did not start - see $RESULTS/service_stdout.txt" >&2; exit 1; }

run_locust() {   # users run_time extra-args...
    local users="$1" run_time="$2"; shift 2
    # --exit-code-on-error 0: failed requests are data, not a crash
    "$PYTHON" -m locust -f locustfile.py --host "$BASE" \
        --headless --users "$users" --spawn-rate "$SPAWN_RATE" --run-time "$run_time" \
        --exit-code-on-error 0 "$@"
}

if [ "$SKIP_BASELINE" != "1" ]; then
    echo; echo "=== single-user baseline ==="
    "$PYTHON" tools/baseline.py
fi

echo; echo "=== warm-up: 50 users, 30 s, not recorded ==="
run_locust 50 30s --only-summary
sleep 5

for users in $LEVELS; do
    echo; echo "=== $users users ==="
    curl -sf -X POST "$BASE/internal/stats/reset" >/dev/null
    run_locust "$users" "$RUN_TIME" --reset-stats --only-summary \
        --csv "$RESULTS/u$users" --html "$RESULTS/u$users.html"
    curl -sf "$BASE/internal/stats" > "$RESULTS/u${users}_server.json"
    sleep 5   # let the queue drain between levels
done

cleanup
trap - EXIT
"$PYTHON" summarize.py "$RESULTS"
