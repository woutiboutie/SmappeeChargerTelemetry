#!/usr/bin/env bash
# Stress test against a fresh MySQL + backend stack.
#
# Usage: perf/run.sh <label> [StressTest options...]
#   perf/run.sh baseline
#   perf/run.sh after --stage-seconds 60
#
# Runs under its own compose project (telemetry-perf) with its own volumes, so the regular dev stack and its data are
# not touched. The stack is rebuilt from the working tree, started empty, measured, and removed (down -v) afterwards.
# Container CPU time (cumulative ns) and memory are sampled every ~2 s into perf/results/<label>-stats.tsv; the
# report turns them into average CPU per container per stage.
set -euo pipefail

LABEL="${1:?usage: perf/run.sh <label> [options]}"
shift
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/perf/results"
PROJECT="telemetry-perf"
mkdir -p "$OUT"

if [ -z "${DOCKER_HOST:-}" ] && command -v podman >/dev/null 2>&1; then
  export DOCKER_HOST="unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')"
fi
COMPOSE=(docker-compose -p "$PROJECT" -f "$ROOT/docker-compose.yml")
STATS_CMD=(podman stats)
command -v podman >/dev/null 2>&1 || STATS_CMD=(docker stats)

cleanup() {
  [ -n "${STATS_PID:-}" ] && kill "$STATS_PID" 2>/dev/null || true
  "${COMPOSE[@]}" down -v --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

echo "== building and starting mysql + backend ($PROJECT)"
"${COMPOSE[@]}" down -v --remove-orphans >/dev/null 2>&1 || true
"${COMPOSE[@]}" up -d --build mysql backend

echo "== waiting for backend health"
for _ in $(seq 1 120); do
  curl -fsS -o /dev/null http://localhost:8080/api/v1/health 2>/dev/null && break
  sleep 2
done
curl -fsS -o /dev/null http://localhost:8080/api/v1/health

printf 'time_ms\tname\tcpu_ns\tmem\n' > "$OUT/$LABEL-stats.tsv"
(
  while true; do
    "${STATS_CMD[@]}" --no-stream --format '{{.Name}}\t{{.CPUNano}}\t{{.MemUsage}}' 2>/dev/null \
      | grep "$PROJECT" | sed "s/^/$(python3 -c 'import time; print(int(time.time()*1000))')\t/" \
      >> "$OUT/$LABEL-stats.tsv" || true
    sleep 2
  done
) &
STATS_PID=$!
disown "$STATS_PID"

echo "== running stress test"
java "$ROOT/perf/StressTest.java" run --base http://localhost:8080 --label "$LABEL" --out "$OUT" \
  --stats "$OUT/$LABEL-stats.tsv" "$@"

"${COMPOSE[@]}" logs backend > "$OUT/$LABEL-backend.log" 2>&1 || true
echo "== done: $OUT/$LABEL.md"
