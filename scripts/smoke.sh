#!/usr/bin/env bash
# Smoke test for the telemetry REST API (ADR 0011, telemetry-api javadoc).
# Usage: scripts/smoke.sh [base-url]   (default http://localhost:8080)
# Waits for /api/v1/health, then exercises the endpoints and checks status codes and key fields.
# Exits non-zero on the first mismatch.
set -euo pipefail

BASE_ROOT="${1:-http://localhost:8080}"
BASE_ROOT="${BASE_ROOT%/}"
API="$BASE_ROOT/api/v1"
CHARGER="smoke-$(date +%s)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
FAILS=0

fail() { echo "FAIL: $*" >&2; FAILS=$((FAILS + 1)); }
pass() { echo "ok:   $*"; }

# Request helper: sets STATUS and BODY. Arguments: method, path, [json-file].
req() {
  local method="$1" path="$2" data="${3:-}"
  local out="$WORK/body"
  if [ -n "$data" ]; then
    STATUS=$(curl -sS -o "$out" -w '%{http_code}' -X "$method" \
      -H 'Content-Type: application/json' --data-binary "@$data" "$API$path")
  else
    STATUS=$(curl -sS -o "$out" -w '%{http_code}' -X "$method" "$API$path")
  fi
  BODY="$(cat "$out")"
}

expect_status() { # expected, label
  if [ "$STATUS" = "$1" ]; then pass "$2 -> $STATUS"; else fail "$2: expected $1, got $STATUS: $BODY"; fi
}

expect_contains() { # needle, label
  if printf "%s" "$BODY" | grep -E -q -- "$1"; then pass "$2 contains $1"; else fail "$2: body lacks $1: $BODY"; fi
}

# 1. Wait for health (up to ~3 minutes).
echo "waiting for $API/health ..."
for _ in $(seq 1 90); do
  STATUS=$(curl -s -o /dev/null -w '%{http_code}' "$API/health" || true)
  [ "$STATUS" = "200" ] && break
  sleep 2
done
req GET /health
expect_status 200 "GET /health"

# 2. Build payloads with python3 in isolated mode. Timestamps are 5-minute aligned, in the past, Z-suffixed.
python3 -I - "$WORK" "$CHARGER" <<'PY'
import json, sys, datetime as dt
work, charger = sys.argv[1], sys.argv[2]
now = dt.datetime.now(dt.timezone.utc).replace(second=0, microsecond=0)
base = now - dt.timedelta(minutes=now.minute % 5, hours=1)   # a 5-minute boundary, one hour ago
def ts(i):
    return (base + dt.timedelta(minutes=5 * i)).strftime('%Y-%m-%dT%H:%M:%SZ')
def body(samples, rated=22000):
    return {"charger": {"ratedPowerW": rated, "firmwareVersion": "smoke-1"}, "samples": samples}
valid = body([
    {"timestamp": ts(0), "sequence": 1, "energyWh": 1000000, "temperatureC": 30.5},
    {"timestamp": ts(1), "sequence": 2, "energyWh": 1001800, "temperatureC": 31.0},
    {"timestamp": ts(2), "sequence": 3, "energyWh": 1003600, "temperatureC": 31.2},
])
negative = body([{"timestamp": ts(3), "sequence": 4, "energyWh": -5, "temperatureC": 30.0}])
json.dump(valid, open(f"{work}/valid.json", "w"))
json.dump(negative, open(f"{work}/negative.json", "w"))
open(f"{work}/malformed.json", "w").write('{"charger": {"ratedPowerW": 22000}, "samples": [')
print(f"charger={charger} first_interval={ts(0)}")
PY

INGEST="/chargers/$CHARGER/samples"

# 3. Ingest a valid batch: 200, three CREATED outcomes.
req POST "$INGEST" "$WORK/valid.json"
expect_status 200 "POST valid batch"
expect_contains '"CREATED"' "valid batch"

# 4. Replay the same batch: 200 with DUPLICATE outcomes (ADR 0002).
req POST "$INGEST" "$WORK/valid.json"
expect_status 200 "POST replayed batch"
expect_contains '"DUPLICATE"' "replayed batch"

# 5. A batch with a hard-invalid sample: 422, nothing stored (ADR 0004).
req POST "$INGEST" "$WORK/negative.json"
expect_status 422 "POST negative energy"
expect_contains '"NEGATIVE_ENERGY"' "422 body"
expect_contains '"serverTime"' "422 body"

# 6. Malformed JSON: 400 (ADR 0011).
req POST "$INGEST" "$WORK/malformed.json"
expect_status 400 "POST malformed JSON"

# 7. Latest reading: 200 with the chargerId and a reading.
req GET "/chargers/$CHARGER/readings/latest"
expect_status 200 "GET latest"
expect_contains "\"chargerId\"" "latest"

# 8. Reading at one interval: 200 and the wrapped reading (ADR 0011).
FIRST_TS=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["samples"][0]["timestamp"])' "$WORK/valid.json")
req GET "/chargers/$CHARGER/readings/$FIRST_TS"
expect_status 200 "GET reading at interval"
expect_contains "\"reading\"" "reading at interval"

# 9. Belief series over the batch range (from/to are inclusive, Z instants so no +/space issue).
FROM_TS="$FIRST_TS"
TO_TS=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["samples"][-1]["timestamp"])' "$WORK/valid.json")
req GET "/chargers/$CHARGER/readings?from=$FROM_TS&to=$TO_TS"
expect_status 200 "GET readings range"
expect_contains "\"items\"" "readings range"

# 10. History of one interval: 200 with exactly one revision (the replay added none, the 422 stored nothing).
req GET "/chargers/$CHARGER/readings/$FIRST_TS/history"
expect_status 200 "GET history"
expect_contains '"totalRevisions" *: *1([^0-9]|$)' "history"

# 11. Energy over the range: 200 (ADR 0007).
req GET "/chargers/$CHARGER/energy?from=$FROM_TS&to=$TO_TS"
expect_status 200 "GET energy"
expect_contains "\"items\"|\"energyWh\"" "energy"

# 12. Ingest batches: 200, newest first, with counts.
req GET "/chargers/$CHARGER/ingest-batches?limit=10"
expect_status 200 "GET ingest-batches"
expect_contains "\"items\"" "ingest-batches"

# 13. Charger list and single charger.
req GET "/chargers/$CHARGER"
expect_status 200 "GET charger"
expect_contains "\"$CHARGER\"" "charger"
req GET "/chargers?limit=1"
expect_status 200 "GET chargers"
expect_contains "\"items\"" "chargers list"

# 14. Unknown charger on a read endpoint: 404 (ADR 0011).
req GET "/chargers/does-not-exist-$CHARGER/readings/latest"
expect_status 404 "GET unknown charger"

# 15. Invalid chargerId on ingest: 400 (ADR 0011).
STATUS=$(curl -sS -o "$WORK/body" -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  --data-binary "@$WORK/valid.json" "$API/chargers/bad%20id/samples")
BODY="$(cat "$WORK/body")"
expect_status 400 "POST invalid chargerId"

if [ "$FAILS" -ne 0 ]; then
  echo "smoke: $FAILS check(s) failed" >&2
  exit 1
fi
echo "smoke: all checks passed"
