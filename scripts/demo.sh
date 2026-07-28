#!/usr/bin/env bash
set -euo pipefail

BASE_URL="http://localhost:8080"

send_message() {
  local to="$1"
  local label="$2"
  echo "-> sending to ${to} (${label})"
  curl -s -X POST "${BASE_URL}/api/v1/messages" \
    -H "Content-Type: application/json" \
    -d "{\"to\":\"${to}\",\"from\":\"+15005550006\",\"body\":\"Hello from the migration demo\"}"
  echo
}

echo "=== SMS Gateway Migration Demo ==="
echo
echo "--- Step 1: baseline traffic (default 20% rollout to Infobip) ---"
send_message "+15550005678" "buckets to TWILIO"
send_message "+19000000060" "buckets to INFOBIP"
send_message "+19000000061" "buckets to INFOBIP"
echo

echo "--- Step 2: enabling Infobip chaos (simulated outage) ---"
curl -s -X POST "${BASE_URL}/api/v1/admin/chaos/infobip?enabled=true"
echo
echo

echo "--- Step 3: sending Infobip-bucketed traffic; watch it fail over to Twilio ---"
for number in "+19000000060" "+19000000061" "+19000000062" "+19000000063"; do
  send_message "${number}" "forced to INFOBIP, chaos ON"
done
echo

echo "--- Step 4: circuit breaker state (should be OPEN) ---"
curl -s "${BASE_URL}/actuator/circuitbreakers"
echo
echo

echo "--- Step 5: relevant metrics ---"
echo "sms.send.attempts:"
curl -s "${BASE_URL}/actuator/metrics/sms.send.attempts"
echo
echo "sms.fallback.count:"
curl -s "${BASE_URL}/actuator/metrics/sms.fallback.count"
echo
echo

echo "--- Step 6: disabling Infobip chaos (provider recovers) ---"
curl -s -X POST "${BASE_URL}/api/v1/admin/chaos/infobip?enabled=false"
echo
echo

echo "--- Step 7: waiting for wait-duration-in-open-state (10s) to elapse ---"
sleep 11

echo "--- Step 8: sending recovery traffic (breaker should go half-open -> closed) ---"
send_message "+19000000060" "forced to INFOBIP, chaos OFF, recovery"
send_message "+19000000061" "forced to INFOBIP, chaos OFF, recovery"
send_message "+19000000062" "forced to INFOBIP, chaos OFF, recovery"
echo

echo "--- Step 9: final circuit breaker state (should be CLOSED) ---"
curl -s "${BASE_URL}/actuator/circuitbreakers"
echo
echo

echo "Demo complete."
