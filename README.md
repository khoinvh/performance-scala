# performance-scala

Load / stress test project with **Gatling (Scala) + Maven**.

- Each simulation sets its own load (tps, total time, ramp-up); `-Dtps` / `-Dtime` override it
- One folder per run, with the first **OK** sample and the first **KO** samples of every request (request headers/body, response, session data, secrets masked)
- Live console every 5 s: progress bar, users remaining / active / done, OK / KO per request; final table with min, p95, p99, max
- SLA checks (p95, p99, error rate): the run exits non-zero when they are missed, so CI can fail the build
- Local mock API to debug the scripts before pointing them at a real environment

## Requirements

- Java 11+ (Java 17 recommended)
- Nothing else: `./mvnw` downloads Maven and Gatling on first run

> Gatling is pinned to 3.15.1 because 3.16+ needs Java 17 to build the HTML report. On Java 17, bump `gatling.version` in `pom.xml`.

## Debug locally (mock API)

**Command line** (any machine):

```bash
# terminal 1: fake API on http://localhost:8080
./mvnw -q test-compile exec:java

# terminal 2
./run.sh CheckoutSimulation -Dtps=1 -Dtime=1      # 1 user, quick check
./run.sh CheckoutSimulation -Dtps=20 -Dtime=600   # 20 journeys/s, 10 min total
```

**IntelliJ** (optional, local only): create `src/test/scala/perf/Debug.scala`, an `object Debug` whose `main`
starts the mock and calls `io.gatling.app.Gatling.main` with `--simulation perf.simulations.CheckoutSimulation`.
It is in `.gitignore`, so each developer keeps their own; run it with the green ▶ (or 🐞 for breakpoints).

## Load test (real environment)

```bash
./run.sh CheckoutSimulation -DbaseUrl=https://staging.example.com
./run.sh CheckoutSimulation -DbaseUrl=https://staging.example.com -Dtps=60 -Dtime=1800
```

**Never run against production without written approval.**

### Target and load shape: decided by each simulation

```scala
class CheckoutSimulation extends PerfSimulation(
  baseUrl = "http://localhost:8080",
  tps = 60,
  timeSec = 900,
  rampUpSec = 300
) {
  private val httpProtocol = http.baseUrl(targetUrl)
  ...
}
```

| Property | Meaning | When empty |
| --- | --- | --- |
| `-DbaseUrl` | System under test | code value |
| `-Dtps` | Journeys per second at full load (1 journey = login + products + order = 3 requests) | code value |
| `-Dtime` | **Total** run time in seconds, ramp-up included | code value |
| `-DrampUp` | Seconds to go from 1 to `tps` (capped at `time`) | code value, 300 by default |

`-Dtps=20 -Dtime=600` with the default ramp-up = 5 min ramp 1 → 20/s, then 5 min at 20/s.

### Other settings

| Property | Default | Meaning |
| --- | --- | --- |
| `slaP95Ms` / `slaP99Ms` | 800 / 1500 | Response-time targets (all requests) |
| `slaErrorPct` | 1.0 | Max % of failed requests |
| `koSamplesPerError` | 3 | KO samples kept per request name + error message |
| `progressSec` | 5 | Console refresh interval |
| `maskKeys` | `authorization,cookie,...,password,token` | Values replaced by `***` in saved samples |

These can also be given as environment variables (`slaErrorPct` → `SLA_ERROR_PCT`).

## Output

```
results/20261219_073712_CheckoutSimulation/
├── OK/                                   first OK sample per request
│   └── POST_api_orders.txt
├── KO/                                   first N KO samples per request + error
│   ├── POST_api_orders__status.find.is_200_found_503__1.txt
│   └── POST_api_orders__jsonPath_.status_.find.is_success_found_error__1.txt
├── report/…/index.html                   Gatling HTML report
├── run.json                              settings, start time, host, git commit
├── summary.txt / summary.json            final table + SLA verdict
└── console.log
```

Each sample file has three sections: **REQUEST** (method, URL, headers, body), **RESPONSE** (status, headers, body) and **SESSION** (the virtual user's data: username, token, saved ids…).

A request is **KO** when the status is wrong **or** the body says it failed (e.g. `200` with `{"status":"error"}`), because every request has both a status check and a body check.

The newest 30 run folders are kept (`KEEP_RUNS=50 ./run.sh CheckoutSimulation` to change).

## Console

Every 5 s, a snapshot:

```
======== 00:26:54 | elapsed 00:20 / 00:35 ========================================
[=================------------- 57%]   users: remaining 158 | active 38 | done 87
request                            OK       KO
GET /api/products                 107        0
POST /api/login                   124        0
POST /api/orders                   84        3
All requests                      315        3
```

- **remaining**: journeys not started yet, **active**: running now, **done**: finished (OK or KO)
- OK / KO: since the start of the run

At the end, the FINAL table adds count, KO%, average req/s, min, p95, p99, max per request, then the SLA verdict.

## Project layout

```
src/test/scala/perf/
├── config/PerfConfig.scala          shared settings (SLA, masking)
├── simulations/CheckoutSimulation   the user journey + its baseUrl and load defaults
├── support/
│   ├── PerfSimulation.scala         base class: baseUrl, load shape, run.json, live stats, SLA assertions
│   ├── Load.scala                   tps / time / rampUp -> Gatling injection
│   ├── Api.scala                    timed(...) for each request, journey(...) for user counts
│   ├── LiveStats.scala              histograms + 5 s console + summary
│   ├── SampleAppender.scala         saves OK/KO samples, masks secrets
│   └── RunContext.scala             run folder, JSON writer
└── mock/MockServer.scala            local fake API (3% body errors, 1% HTTP 503)
src/test/resources/
├── data/users.csv                   test accounts (feeder)
├── bodies/order.json                request body template
├── gatling.conf                     percentiles 50/90/95/99
└── logback-test.xml                 routes Gatling's request/response dump to SampleAppender
```

### Adding an API

```scala
private val cancel = timed("DELETE /api/orders/{id}") {
  http("DELETE /api/orders/{id}")
    .delete("/api/orders/#{orderId}")
    .header("Authorization", "Bearer #{token}")
    .check(status.is(204))
}
```

Use the same name in `timed(...)` and `http(...)`: that name groups the console stats and the OK/KO sample files.

## Running the load somewhere other than a laptop

60 journeys/s (≈180 req/s) is light for Gatling; a laptop can generate it. The reasons to move are **network** (Wi-Fi latency ends up in the numbers) and **long runs** (a sleeping laptop ends a 2 h soak test). Run the generator close to the system under test:

```bash
docker build -t perf-scala .
docker run --rm -v "$PWD/results:/app/results" perf-scala CheckoutSimulation -DbaseUrl=https://staging.example.com -Dtps=60
```

On AWS: one `c5.large` (2 vCPU) in the same region as the target is plenty for this load. Watch the generator's own CPU while testing: above ~70% the numbers measure the generator, not the server.

## How "first sample per API" works with many users at once

Hundreds of virtual users finish requests at the same moment on different threads. If two of them both checked "do we have an OK sample for `POST /api/orders` yet?" and both saw "no", both would write the file.
`ConcurrentHashMap.newKeySet().add(name)` does the check and the insert as one atomic step: exactly one thread gets `true` and writes the sample; every other thread gets `false` and skips. KO samples use `computeIfAbsent(...).incrementAndGet()` the same way to keep exactly N per error.
