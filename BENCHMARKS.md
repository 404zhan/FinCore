# FinCore performance and correctness

**December 30, 2026** · [Reproduction guide](docs/RUN.md#reproduce-the-load-test) · [HTTP measurements](bench/http.json) · [Integrity audit](bench/integrity.json) · [JaCoCo](bench/coverage.csv)

## Transfer workload

One Apple M1 host with 8 GB RAM ran the client, API and PostgreSQL 14.19. The server used Temurin 21.0.3 with a 512 MB maximum heap, a 16-connection Hikari pool and PostgreSQL defaults for durability (fsync and synchronous_commit on). The test used loopback HTTP without TLS. Redis and Kafka were disabled. The PostgreSQL outbox and local notification worker were active.

[The client](bench/load.py) created 24 fictional customers and deposited ₹10,000 in each account. Each client transferred ₹1 to the next account in a ring, using a fresh key per payment, a bearer token and a persistent HTTP connection. Each account received as many payments as it sent. Requests waited for the previous response. No retries, think time or separate arrival-rate generator were used.

After 100 warm-up requests per client, each made 4,200 measured requests. The timer covers sending the request, reading and decoding the response and checking the receipt. Throughput divides successful completions by wall time. Latency uses the nearest rank over successful requests.

| Measure | [Baseline](bench/baseline-http.json) | [Final](bench/http.json) |
|---|---:|---:|
| Successful transfers | 100,800 | 100,800 |
| HTTP or validation failures | 0 | 0 |
| Measured seconds | 36.5397 | 37.0102 |
| Transfers/s | 2,758.64 | 2,723.58 |
| Median time | 4.626 ms | 4.599 ms |
| p95 | 24.061 ms | 24.043 ms |
| p99 | 77.504 ms | 77.404 ms |
| Maximum | 253.792 ms | 309.678 ms |
| Pending events at first check | 72,185 | 42,899 |
| Pending after drain | 0 | 0 |

### What changed

[The baseline](https://github.com/404zhan/FinCore/tree/21ae038) selected 250 IDs at a time, then acknowledged events and wrote inbox rows with a 250 ms delay between batches. [The revised worker](src/main/java/dev/fincore/Events.java) combines selection and delivery in one SQL statement and uses a 25 ms delay. The first post-load check found **40.6% fewer queued events**, with **1.3% lower measured transfer throughput**. Both runs eventually produced 206,424 notices. The queue grew during both bursts, so the transfer rate exceeds the observed notification capacity. The snapshots include time for balance checks and query execution. They are not direct measurements of delivery latency.

[Baseline queue](bench/baseline-immediate.json) · [Final queue](bench/immediate.json) · [Baseline after drain](bench/baseline-integrity.json) · [Final after drain](bench/integrity.json)

### Account history lookup

[SQL experiment](bench/history.sql) · [CSV results](bench/history.csv)

Two PostgreSQL temporary tables contained identical copies of the 103,224 payments. One had no indexes. The other had composite indexes on source and destination, each followed by descending creation time and ID. Each query fetched the newest 50 incoming or outgoing payments. After 24 warm-ups per variant, the test alternated order across 96 timed queries per variant. PostgreSQL EXPLAIN ANALYZE measured execution with node timing off.

| History query | Median | p95 |
|---|---:|---:|
| No indexes | 17.0575 ms | 22.286 ms |
| Two composite indexes | 0.061 ms | 0.0835 ms |

The median fell **99.64%** on these warm temporary tables. This comparison excludes HTTP, authentication, planning, index maintenance and serialization. It applies to this query and dataset only.

## Correctness evidence

- The [post-run SQL audit](bench/check.sql) counted 24 deposits, 2,400 warm-up transfers and 100,800 measured transfers. All 103,224 payments had two offsetting entries. Net balance including clearing was zero. No duplicated actor/key pairs, mismatched account balances or unexpected customer balances were observed.
- A separate concurrency test submitted 32 attempts with one key and verified one deposit. Another submitted 40 withdrawals of 100 paise against 1,000 paise. Ten succeeded and 30 conflicted.
- A forced audit insertion failure after balance updates rolled back the payment and both balances. Other tests exercise permissions, validation, reversals, immutability, session rotation and account states.
- Local Maven verification passed nine HTTP/PostgreSQL tests and two Mockito tests. JaCoCo recorded 254 of 276 executable Java lines (92.0%). The mock tests cover a broker failure and a cache hit. The [GitHub Actions run](https://github.com/404zhan/FinCore/actions/runs/52699988876) passed both the PostgreSQL suite and the [Compose smoke test](bench/events.sh), which checked a real Redis cache entry, inbox notice and Kafka message separately from the benchmarks.

## Interpretation

There was one run per worker configuration on a shared laptop. UUIDs, database layout, scheduling and background work vary. The runs do not establish maximum sustainable throughput, statistically significant differences, WAN latency, uptime, crash durability or production capacity. A closed-loop workload reduces the arrival rate during stalls. A sustained open-loop test with measured queue age and externally hosted clients would be needed for capacity planning.
