# run_tests.ps1 - runs the whole SIS 4 load test against shop-service, headless.
#
#   powershell -ExecutionPolicy Bypass -File run_tests.ps1
#   powershell -ExecutionPolicy Bypass -File run_tests.ps1 -Levels "130,140"    (keep the quotes)
#   powershell -ExecutionPolicy Bypass -File run_tests.ps1 -PoolSize 12 -Results results-pool12 -SkipBaseline
#
# 1. builds shop-service (Maven wrapper) if the jar is missing
# 2. records the machine and software in $Results/environment.txt
# 3. starts shop-service on 127.0.0.1:8000
# 4. single-user baseline (tools/baseline.py) - the service times
# 5. warm-up: 50 users for 30 s, not recorded (JIT, caches, pools)
# 6. per level: reset /internal/stats, run Locust, save /internal/stats -> $Results/u<N>_server.json
#    Locust stats are reset once every user is spawned (--reset-stats), so the CSVs cover the
#    steady state only. The server stats cover the whole level including ramp-up.
# 7. stops the service, even if a run fails, then builds $Results/summary.md

param(
    # a comma-separated string: "-File ... -Levels 130,140" would not arrive as an array
    [string]$Levels = "50,100,130,150,175,200,250,300,400,500",
    [int]$SpawnRate = 25,
    [string]$RunTime = "90s",
    [switch]$SkipBaseline,
    # experiments: run the same test with another pool size, into another folder
    [int]$PoolSize = 6,
    [string]$Results = "results"
)

$ErrorActionPreference = "Stop"
$LevelList = @($Levels -split '[,\s]+' | Where-Object { $_ } | ForEach-Object { [int]$_ })
Set-Location $PSScriptRoot
New-Item -ItemType Directory -Force $Results | Out-Null
$jar = "shop-service/target/shop-service.jar"

# Java's NIO selector on Windows uses a Unix-domain socket in the temp folder. Some setups
# (sandboxes, unusual TEMP paths) refuse it, so keep it inside the project.
$udsDir = Join-Path $PSScriptRoot ".jdk-tmp"
New-Item -ItemType Directory -Force $udsDir | Out-Null

function Stop-Service8000 {
    # "java" is often a launcher that starts the real JVM as a child process,
    # so stop whatever is listening on the port rather than the PID we started.
    $c = Get-NetTCPConnection -LocalPort 8000 -State Listen -ErrorAction SilentlyContinue
    foreach ($procId in @($c.OwningProcess | Select-Object -Unique)) {
        Stop-Process -Id $procId -Force -ErrorAction SilentlyContinue
    }
}

function Invoke-Locust([int]$users, [string]$runTime, [string[]]$extra) {
    python -m locust -f locustfile.py --host http://127.0.0.1:8000 `
        --headless --users $users --spawn-rate $SpawnRate --run-time $runTime `
        --exit-code-on-error 0 @extra
    # failed requests are data, not a crash; only a non-zero exit is a real Locust problem
    if ($LASTEXITCODE -ne 0) { throw "locust failed at $users users" }
}

if (Get-NetTCPConnection -LocalPort 8000 -State Listen -ErrorAction SilentlyContinue) {
    throw "port 8000 is already in use - stop whatever is running there first"
}

# --- build if needed ---
if (-not (Test-Path $jar)) {
    Push-Location shop-service
    & .\mvnw.cmd -q -B package -DskipTests
    $built = $LASTEXITCODE
    Pop-Location
    if ($built -ne 0) { throw "build failed" }
}

# --- record the conditions next to the numbers ---
$cpu = (Get-CimInstance Win32_Processor).Name.Trim()
$ram = [math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB)
$os  = (Get-CimInstance Win32_OperatingSystem).Caption
$javaVersion = (cmd /c "java -version 2>&1" | Select-Object -First 1)
@(
    ""
    "--- run ---"
    "date:        $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')"
    "cpu:         $cpu"
    "ram:         $ram GB"
    "os:          $os"
    "java:        $javaVersion"
    "python:      $(python --version)"
    "locust:      $((python -m locust --version) -join ' ')"
    "target:      shop-service (Spring Boot 3.4.1, application.properties defaults, hikari.maximum-pool-size=$PoolSize) on 127.0.0.1:8000, same machine as Locust"
    "levels:      $($LevelList -join ', ') users"
    "spawn rate:  $SpawnRate users/s"
    "run time:    $RunTime per level, stats reset after ramp-up; 30 s unrecorded warm-up at 50 users"
) | Add-Content -Encoding utf8 $Results/environment.txt
Get-Content $Results/environment.txt -Tail 13

# --- start the service ---
Start-Process java -ArgumentList "`"-Djdk.net.unixdomain.tmpdir=$udsDir`"", "-jar", $jar,
    "--spring.datasource.hikari.maximum-pool-size=$PoolSize", "--spring.datasource.hikari.minimum-idle=$PoolSize" `
    -WindowStyle Hidden -RedirectStandardOutput $Results/service_stdout.txt -RedirectStandardError $Results/service_stderr.txt
try {
    $up = $false
    for ($i = 0; $i -lt 120 -and -not $up; $i++) {
        try { Invoke-WebRequest http://127.0.0.1:8000/actuator/health -UseBasicParsing -TimeoutSec 2 | Out-Null; $up = $true }
        catch { Start-Sleep -Milliseconds 500 }
    }
    if (-not $up) { throw "shop-service did not start - see $Results/service_stdout.txt" }

    if (-not $SkipBaseline) {
        Write-Host "`n=== single-user baseline ==="
        python tools/baseline.py
        if ($LASTEXITCODE -ne 0) { throw "baseline failed" }
    }

    Write-Host "`n=== warm-up: 50 users, 30 s, not recorded ==="
    Invoke-Locust 50 "30s" @("--only-summary")
    Start-Sleep -Seconds 5

    foreach ($users in $LevelList) {
        Write-Host "`n=== $users users ==="
        Invoke-WebRequest http://127.0.0.1:8000/internal/stats/reset -Method Post -UseBasicParsing | Out-Null
        Invoke-Locust $users $RunTime @("--reset-stats", "--only-summary",
                                        "--csv", "$Results/u$users", "--html", "$Results/u$users.html")
        (Invoke-WebRequest http://127.0.0.1:8000/internal/stats -UseBasicParsing).Content |
            Set-Content -Encoding utf8 "$Results/u${users}_server.json"
        Start-Sleep -Seconds 5   # let the queue drain between levels
    }
}
finally {
    Stop-Service8000
}

python summarize.py $Results
