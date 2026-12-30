# Design notes

## One database transaction per payment

The system uses a single currency. The zero UUID represents a clearing account so simulated deposits and withdrawals have an opposing entry. Only clearing may go negative. No external money moves.

1. Spring Security validates the signed access token. The service takes the actor ID from its subject. An account identifier alone grants no access.
2. At PostgreSQL READ COMMITTED, an advisory transaction lock serializes an actor and request UUID. An identical replay returns the existing receipt. A changed payload conflicts. A unique constraint backs this up. A hash collision can serialize unrelated requests.
3. The transaction locks both account rows in UUID order. Opposite-direction transfers therefore use a consistent order. Ownership, account states, funds and integer limits are checked on the locked balances.
4. The service inserts the payment, updates both balances, writes offsetting journal entries, appends the audit event and enqueues an outbox row. A deferred constraint checks that the entries match the payment at commit. Any failure rolls back all these changes.
5. The HTTP response includes the payment UUID. If the response is lost after commit, the client can replay its request. A reversal is a separate opposite payment with a unique reference to the original.

PostgreSQL rejects ordinary updates and deletes of posted journal records. A database owner can bypass these controls. Balances are a mutable projection. Reconciliation compares every balance to its signed entries and checks each payment pair. Operators should investigate differences before posting corrections.

## Events and receipts

A scheduled worker claims pending rows using SKIP LOCKED. With streaming disabled, one statement acknowledges a batch and inserts local notices in the same transaction. One owner receives one notice per payment even when both accounts belong to the same customer.

With streaming enabled, the worker publishes a UUID as both key and value to `fincore.posted` before acknowledging the row. A crash after publish can produce duplicates. Use payment ID as a consumer deduplication key. Failed deliveries are rescheduled after 15 seconds. Monitor pending events and attempts using the admin endpoint. Broker outages delay notices. This is a single-node development setup.

Redis can cache immutable receipts for five minutes. Only the sender and recipient can populate their own cache keys. There is no account ownership reassignment. Mutable balances always come from PostgreSQL. Cache failures fall back to SQL.

## Boundaries

- This is a local simulation. Anyone who registers can simulate deposits. Use fictional data and keep HTTP on loopback.
- Passwords use bcrypt. Access tokens last 15 minutes. Refresh tokens are stored as hashes and rotate with a seven-day lifetime. Logout removes the presented refresh token. Previously issued access tokens remain valid until expiry. The browser keeps credentials in memory.
- Before any external deployment, address TLS, secret rotation, identity proofing, login throttling, MFA, fraud controls, separation of database roles, recovery drills and monitoring. No compliance certification, settlement integration or real financial controls are implied.
- The database holds historical events, accounts and expired sessions. A sustained service would need retention policies, backpressure, broker outage handling, multiple replicas, operational alerts and capacity validation.
- The integration suite assumes an isolated database and creates fixtures, including a temporary test constraint. Never run it against an important database.
