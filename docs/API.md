# Working with the API

Open [Swagger UI](http://localhost:8080/swagger-ui.html) and expand the operations. For an authenticated call, run register or login, copy just the returned `accessToken` and paste it under **Authorize**. OpenAPI JSON is available at `/v3/api-docs`. The API prefix below is `/api`.

Every amount, balance and delta is an **integer number of INR paise**. The dashboard converts rupees to paise. A positive amount of 12525 moves ₹125.25. Each payment is capped at 100,000,000 paise. The all-zero UUID is reserved for simulation clearing.

## Example transfer

Run from a shell with curl, jq, OpenSSL and uuidgen. This creates a new fictional user on each run.

```bash
set -e
api=http://localhost:8080/api
token=$(curl -fsS "$api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$(uuidgen)@example.org\",\"password\":\"$(openssl rand -hex 16)\"}" | jq -er .accessToken)
bank() {
  curl -fsS -H "Authorization: Bearer $token" -H 'Content-Type: application/json' "$@"
}
a=$(bank "$api/accounts" -d '{"label":"Everyday"}' | jq -er .id)
b=$(bank "$api/accounts" -d '{"label":"Travel"}' | jq -er .id)
bank "$api/accounts/$a/deposits" -H "Idempotency-Key: $(uuidgen)" -d '{"amount":50000}'
key=$(uuidgen)
for attempt in 1 2; do
  bank "$api/transfers" -H "Idempotency-Key: $key" \
    -d "{\"source\":\"$a\",\"destination\":\"$b\",\"amount\":12525}" | jq .id
done
bank "$api/requests/$key" | jq .
bank "$api/accounts" | jq 'map({label,balance})'
```

Expect one payment ID across both attempts and balances of 37,475 and 12,525 paise. The retry returns the original receipt.

## Route guide

| Method | Path | Purpose |
|---|---|---|
| POST | /auth/register, /auth/login | Email and password (10 characters minimum, 72 UTF-8 bytes maximum) |
| POST | /auth/refresh, /auth/logout | Supply a refreshToken. Rotation invalidates the prior refresh token |
| GET | /me | Identity and role |
| GET, POST | /accounts | List owned accounts or create one with a label |
| GET, PATCH | /accounts/{id} | Inspect or set state to OPEN, FROZEN or CLOSED |
| POST | /accounts/{id}/deposits, /accounts/{id}/withdrawals | Simulate cash in or out using amount |
| POST | /transfers | Move amount from source to destination |
| GET | /accounts/{id}/payments?page=0 | Journal history, 50 per page |
| GET | /accounts/{id}/entries | Last 50 signed postings |
| GET | /payments/{id} | Receipt available to either side |
| GET | /requests/{key} | Find your successful payment by idempotency key |
| GET | /notifications | Last 50 notifications |
| POST | /admin/payments/{id}/reversals | Compensate one original payment |
| GET | /admin/audit | Latest 100 account and payment actions |
| GET | /admin/reconciliation | Compare account balances to journal totals |
| GET | /admin/outbox | Pending and retrying event counts |

## Failure handling

- For deposits, withdrawals, transfers and reversals, send an **Idempotency-Key** header containing a UUID. Generate it once per intended payment. After an ambiguous timeout, look up the request or resend the same payload and key. Only committed requests reserve the key.
- HTTP 400 indicates malformed input. HTTP 401 means the credential is missing, invalid or expired. HTTP 403 indicates insufficient privileges. An inaccessible account or receipt can return 404.
- HTTP 409 covers insufficient balance, unavailable account, conflicting key, duplicate reversal and integrity conflicts. For a temporary database failure (503), retry with bounded backoff and the original key.
- Account creation has no idempotency key. Inspect the account list before retrying. Offset pages may shift when new payments arrive.
- Reversals require both accounts to be open and sufficient funds on the receiving side of the original payment. The original record remains immutable. A reversed receipt still describes the original posting.

## Local administrator

Register a separate fictional user such as `operator@example.org`. From the Compose project directory, promote only that test account, then log in again to obtain an administrator token.

```bash
docker compose exec db psql -U fincore -d fincore \
  -c "UPDATE customers SET role='ADMIN' WHERE email='operator@example.org';"
```

Look for UPDATE 1. Administrator access includes reversals, audit, reconciliation, outbox status and bearer-protected `/actuator/prometheus`. Ordinary account routes remain scoped to the signed-in owner. Use `GET /actuator/health` for unauthenticated health checks.
