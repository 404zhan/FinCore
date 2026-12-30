# FinCore

**A digital banking simulator built with Java 21, Spring Boot and PostgreSQL.** Open accounts, move fictional rupees, retry a payment and reconcile the resulting ledger.

[![Verify](https://github.com/404zhan/FinCore/actions/workflows/verify.yml/badge.svg)](https://github.com/404zhan/FinCore/actions/workflows/verify.yml)
[Quick start](#quick-start) · [API examples](docs/API.md) · [Design](docs/DESIGN.md) · [Benchmark report](BENCHMARKS.md) · [Runbook](docs/RUN.md)

![FinCore browser dashboard showing fictional funds, a transfer form and clickable receipts](docs/dashboard.png)

## Measured results

| Local test | Observed result |
|---|---:|
| Successful transfers through the authenticated HTTP API | **100,800 / 100,800** |
| Throughput across 24 concurrent clients | **2,723.58 transfers/s** |
| Client latency, median / p95 / p99 | **4.60 / 24.04 / 77.40 ms** |
| Journal entries checked, including setup and warm-up | **206,448** |
| Unbalanced payments / balance discrepancies | **0 / 0** |
| Automated tests / Java line coverage | **11 passed / 92.0%** |

Measured on an Apple M1 with 8 GB RAM over loopback for 37 seconds. The endpoint commits a payment and queues its notification. **42,899 events were still queued** at the first post-run check. The worker subsequently drained the queue. Kafka and Redis were disabled for this load test. See [raw results, limits and before/after comparisons](BENCHMARKS.md).

## Quick start

With Docker Compose v2 and OpenSSL, run these commands from a fresh clone. Generate the ignored .env file only once.

```bash
git clone https://github.com/404zhan/FinCore.git
cd FinCore
(umask 077; set -C; printf 'PGPASSWORD=%s\nFINCORE_SECRET=%s\n' \
  "$(openssl rand -hex 24)" "$(openssl rand -hex 40)" > .env)
docker compose up --build -d
```

Open [localhost:8080](http://localhost:8080) and click **Explore a demo account**. Transfer ₹125.25 from Everyday to Travel fund, open the receipt, then switch accounts to see the matching credit. Freeze either account and try another transfer to exercise the rejection path.

Use **fictional data only**. This local sandbox simulates deposits and withdrawals. It has no bank connection. See the [runbook](docs/RUN.md) for Java-only startup with PostgreSQL, optional services, tests and shutdown.

## How a transfer works

```mermaid
flowchart LR
    Client[Dashboard or REST client] --> Auth[Spring Security · JWT]
    Auth --> Service[Payment service]
    Service --> DB[(PostgreSQL)]
    subgraph tx [One database transaction]
        A[Lock both accounts] --> B[Update balances] --> C[Pair journal entries] --> D[Audit + outbox]
    end
    DB --> A
    D --> W[Outbox worker]
    W --> N[Customer inbox]
    W -. optional .-> K[Kafka]
    Auth -. receipt lookup .-> R[Optional Redis cache]
```

- **Duplicate requests** return the original receipt when the actor, key and payload match. Changed payloads conflict.
- **Concurrent payments** acquire account locks in a consistent order. A database constraint checks each debit and credit pair at commit.
- **Corrections** create compensating entries. An administrator can reverse a payment once and reconcile all accounts.
- **Observability** includes health, protected Prometheus metrics, audit history and pending delivery counts.

## Explore the implementation

| Start here | What to inspect |
|---|---|
| [Ledger.java](src/main/java/dev/fincore/Ledger.java) | Transaction boundaries, funds checks and reversals |
| [Flyway schema](src/main/resources/db/migration/V1__ledger.sql) | Account constraints, journal triggers and indexes |
| [Auth.java](src/main/java/dev/fincore/Auth.java) | Password hashing, JWT issuance and refresh rotation |
| [Events.java](src/main/java/dev/fincore/Events.java) | Batch processing and retries |
| [BankTest.java](src/test/java/dev/fincore/BankTest.java) | Real HTTP requests and PostgreSQL failure scenarios |
| [Swagger UI](http://localhost:8080/swagger-ui.html) | 21 API operations on the running application |

The service uses Spring JDBC so the locking and posting SQL remain explicit. Read the [design notes](docs/DESIGN.md) for security assumptions, operational limitations and recovery behavior.
