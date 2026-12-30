#!/usr/bin/env bash
# Run once on a fresh Compose stack with the events profile enabled.
set -euo pipefail
api=http://127.0.0.1:8080/api
curl -fsS --retry 40 --retry-delay 2 --retry-all-errors http://127.0.0.1:8080/actuator/health
token=$(curl -fsS "$api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$(uuidgen)@example.org\",\"password\":\"$(openssl rand -hex 16)\"}" | jq -er .accessToken)
bank() {
  curl -fsS -H "Authorization: Bearer $token" -H 'Content-Type: application/json' "$@"
}
account=$(bank "$api/accounts" -d '{"label":"Smoke test"}')
owner=$(jq -er .owner <<<"$account")
id=$(jq -er .id <<<"$account")
payment=$(bank "$api/accounts/$id/deposits" -H "Idempotency-Key: $(uuidgen)" -d '{"amount":50000}' | jq -er .id)
bank "$api/payments/$payment" | jq -e '.amount==50000'
docker compose exec -T cache redis-cli GET "fincore:v1:$owner:$payment" | jq -e '.amount==50000'
for i in {1..60}; do
  if bank "$api/notifications" | jq -e --arg p "$payment" 'any(.[]; .payment==$p)' ; then break; fi
  sleep 2
done
bank "$api/notifications" | jq -e 'length==1'
docker compose exec -T broker /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server broker:9092 --topic fincore.posted --from-beginning --max-messages 1 \
  --timeout-ms 20000 | grep -Fx "$payment"
