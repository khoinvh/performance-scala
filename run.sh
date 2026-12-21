#!/usr/bin/env bash
# Usage:  ./run.sh <Simulation> [-D...]
#   ./run.sh CheckoutSimulation                                   load shape from the simulation's code
#   ./run.sh CheckoutSimulation -Dtps=20 -Dtime=600               override: 20 journeys/s, 600 s total (ramp included)
#   ./run.sh CheckoutSimulation -DbaseUrl=https://staging.example.com
#   ./run.sh perf.simulations.CheckoutSimulation                  full class name works too
# Against the local mock: start it first in another terminal with ./mvnw -q test-compile exec:java
#
# Every run gets its own folder: results/<yyyyMMdd_HHmmss>_<simulation>/
#   OK/  KO/  report/ (Gatling HTML)  run.json  summary.txt  summary.json
set -euo pipefail
cd "$(dirname "$0")"

SIMULATION="${SIMULATION:-}"
if [[ $# -gt 0 && "$1" != -* ]]; then SIMULATION="$1"; shift; fi
if [[ -z "$SIMULATION" ]]; then
  echo "Usage: ./run.sh <Simulation> [-Dtps=.. -Dtime=.. -DbaseUrl=..]"
  echo "Simulations:"; ls src/test/scala/perf/simulations/ | sed 's/\.scala$//; s/^/  /'
  exit 2
fi
[[ "$SIMULATION" == *.* ]] || SIMULATION="perf.simulations.$SIMULATION"
if [[ ! -f "src/test/scala/$(echo "$SIMULATION" | tr . /).scala" ]]; then
  echo "Simulation not found: $SIMULATION"; exit 2
fi
KEEP_RUNS="${KEEP_RUNS:-30}"

RUN_DIR="$(pwd)/results/$(date +%Y%m%d_%H%M%S)_${SIMULATION##*.}"
mkdir -p "$RUN_DIR"
GIT_COMMIT="$(git rev-parse --short HEAD 2>/dev/null || echo none)"

# Keep only the newest $KEEP_RUNS run folders.
ls -1dt results/*/ 2>/dev/null | tail -n +"$((KEEP_RUNS + 1))" | xargs -r rm -rf

echo "Simulation: $SIMULATION | Run folder: $RUN_DIR"

set +e
./mvnw -q -B test-compile gatling:test \
  -Dgatling.simulationClass="$SIMULATION" \
  -Dgatling.resultsFolder="$RUN_DIR/report" \
  -DrunDir="$RUN_DIR" \
  -DgitCommit="$GIT_COMMIT" \
  "$@" 2>&1 | tee "$RUN_DIR/console.log"
CODE=${PIPESTATUS[0]}
set -e

echo
if [ "$CODE" -eq 0 ]; then echo "RESULT: PASS (SLA met)"; else echo "RESULT: FAIL (SLA missed or run error, exit $CODE)"; fi
echo "Run folder: $RUN_DIR"
exit "$CODE"
