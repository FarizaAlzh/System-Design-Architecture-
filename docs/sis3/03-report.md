# SIS #3: Database tuning — report

Service: game leaderboard (update score, top N, rank of a player).
Targets from SIS #1: 5 000 writes/s, 2 000 reads/s (1 000 top N + 1 000 rank), p99 < 50 ms.

## 1. Test setup

| | |
|---|---|
| Machine | MacBook Air, 8 CPU cores, Docker Desktop with 8 CPUs |
| Database | PostgreSQL 16 in Docker. Primary: 2 CPU, 1.5 GB. Replica (after only): 2 CPU, 1 GB |
| Data | 1 000 000 players, Pareto score distribution (`sql/02_seed.sql`), the same dump for before and after |
| Load | k6, `constant-arrival-rate`, 1 minute per run, scripts in `scripts/k6/` |
| App | Spring Boot, REST on port 8080, HikariCP |

k6, the application and both databases run on the same laptop, so they share the 8 cores.
The data set is 1M players, not 10M: with 10M rows the baseline full scans would only be 10× slower,
and 1M keeps the dump and the runs small enough for a laptop.
The baseline was measured with the first `docker-compose.yml` (one database, default settings);
the replica and the PostgreSQL settings belong to the "after" version.

Raw results: `01-baseline/` (before), `02-after/` (after).

## 2. Workload and queries

| Operation | Baseline SQL | Optimized SQL |
|---|---|---|
| Update score | `SELECT score` → `INSERT` or `UPDATE` → `count(*) WHERE score > ?` | batched `INSERT ... ON CONFLICT DO UPDATE` + rank lookup, one statement |
| Top N | `ORDER BY score DESC LIMIT N` + `count(*)` for each row (N+1) | one query, `rank()` over the first N index rows |
| Rank | `SELECT score` + `count(*) WHERE score > ?` | `SELECT score, rank_of(score)` |

## 3. Schema and indexes

Baseline (`sql/01_schema.sql`): `leaderboard(user_id varchar(36) PRIMARY KEY, score int)`, no other indexes.

Optimized (`sql/03_optimize.sql`, `sql/04_fix_rank_of.sql`):
- `leaderboard` partitioned by `HASH(user_id)`, 8 partitions;
- index `(score DESC, user_id)`;
- materialized view `score_rank(score, ge_count)`: number of players with this score or more, about 960 rows;
- function `rank_of(score)`: rank from `score_rank`, exact count by the index for the top 10 000.

## 4. EXPLAIN ANALYZE

| Query | Before | After |
|---|---|---|
| Top 10 | Parallel Seq Scan of 1M rows + top-N heapsort, 9 485 buffers, **65.5 ms** | Merge Append of 8 Index Only Scans + Limit, 46 buffers, **0.62 ms** |
| Rank, mid player (`score > 3`) | Parallel Seq Scan, 810 000 rows removed by filter, 9 373 buffers, **47.6 ms** | Index Scan on `score_rank`, 3 buffers, **0.04 ms** |
| Rank, tail player (`score > 1`) | Parallel Seq Scan, 9 360 buffers, **57.1 ms** | same `score_rank` lookup, ~0.04 ms |
| Rank, top player (`score > 1000`) | (Seq Scan, ~50 ms) | Index Only Scan on 8 partitions, 220 rows, 193 buffers, **4.6 ms** |
| Get user by id | Index Scan on the PK, 0.19 ms | Index Scan on `leaderboard_p0_pkey` only (partition pruning), 0.15 ms |

Files: `01-baseline/explain-*.txt`, `02-after/explain-*.txt`.

## 5. Benchmark: before / after

`RPS` is what really went through. If it is lower than the target, the system did not keep up.

### Rank of a player

| Target | Before: RPS | Before: p95 / p99 | After: RPS | After: p95 / p99 |
|---|---|---|---|---|
| 10 | 10 | 32.1 ms / 37.5 ms | 10 | 9.1 ms / 18.2 ms |
| 50 | **24** | 40.5 s / 47.3 s, 8.6% errors | 50 | 6.2 ms / 9.7 ms |
| 100 | **24** | 51.5 s / 60 s, 8.0% errors | 100 | 5.2 ms / 23.1 ms |
| 1000 (random players) | — | — | 1000 | **1.8 ms / 6.9 ms** |
| 1000 (top 1000 players) | — | — | 1000 | 1.7 ms / 4.5 ms |
| 1000 (middle players) | — | — | 1000 | 1.6 ms / 4.0 ms |
| 1000 (players with score 1) | — | — | 1000 | 1.6 ms / 3.9 ms |

### Top 10

| Target | Before: RPS | Before: p95 / p99 | After: RPS | After: p95 / p99 |
|---|---|---|---|---|
| 1 | 1 | 305 ms / 384 ms | 1 | 15.4 ms / 25.9 ms |
| 5 | **3.2** | 55 s / 60 s, 41.5% errors | 5 | 10.5 ms / 12.3 ms |
| 20 | **5** | 60 s / 60 s, 70.5% errors | 20 | 6.6 ms / 9.5 ms |
| 1000 | — | — | 1000 | **1.7 ms / 11.3 ms** |

### Update score

| Target | Before: RPS | Before: p95 / p99 | After: RPS | After: p50 / p95 / p99 |
|---|---|---|---|---|
| 10 | 10 | 35.6 ms / 141 ms | 10 | 6.0 ms / 13.4 ms / 28.9 ms |
| 50 | **25** | 41.4 s / 49.2 s, 4.5% errors | 50 | 3.2 ms / 5.0 ms / 10.7 ms |
| 5000 | — | — | **4 672** | 1.6 ms / 320 ms / 749 ms |
| 15000 (peak ×3) | — | — | **6 663** | 179 ms / 421 ms / 819 ms |

Write before micro-batching (same optimized schema, one transaction per request):
5000 → 2 150 RPS, p95 993 ms, p99 1.18 s; 15000 → 2 007 RPS.

At low rates (10 RPS) latency is a few ms higher than at 1000 RPS: the CPU and the JVM are idle
between requests. This is normal for constant-arrival-rate tests.

## 6. Where every gain comes from

**Index `(score DESC, user_id)` → top 10: 65 ms → 0.6 ms in EXPLAIN.**
Postgres reads the first rows of the index instead of all 1M rows and sorting them
(46 buffers instead of 9 485). `user_id` in the index gives an Index Only Scan with a stable order.

**Top N in one query → top 10 capacity: 3–5 RPS → 1000 RPS with p99 11 ms.**
Before, one request was 11 full scans (1 for the list + 10 `count(*)` for the ranks).
Now `rank()` is computed over the same 10 rows. The ranks are exact: every player with a higher
score is inside the first N rows.

**`score_rank` + `rank_of()` → rank capacity: 24 RPS → 1000 RPS with p99 6.9 ms.**
Before, every rank was a full scan (47–57 ms of CPU on 2 cores = about 24 per second).
Now it is one lookup in a 960-row view (0.04 ms). Players near the top (fewer than 10 000 above them)
get an exact count by the index, at most 10 000 index entries.

**Atomic upsert → no lost updates.**
200 parallel `+1` requests for one player: score is exactly 200
(the database row lock does the work, there is no read-modify-write in Java).

**Micro-batching → write capacity: 2 150 → 4 672 RPS (5000 target), 2 007 → 6 663 RPS (15000 target).**
Before batching the primary was at its 2-CPU limit (200%) at about 2 000 writes/s, and the replica
was almost idle (`02-after/docker-stats-after-fix.txt`). The cost was per transaction: commit,
WAL record, two index updates. Now 4 writer threads write up to 500 updates in one statement.
p50 at 5000 RPS fell from 675 ms to 1.6 ms.

**Read replica → reads do not compete with writes for the primary CPU.**
Top N and rank are read from `postgres-replica` (pool `replica`, 20 connections).
In the write test the primary is at 105–204% CPU; without the replica the 2 000 reads/s would need
the same 2 CPUs.

**Connection pools → no 30 s waits.**
Before: one pool of 10 connections, 30 s timeout. Slow queries held all connections, requests waited
in the pool and failed after 30 s (all the 4–70% errors above). After: primary and replica pools,
20 connections each, 2 s timeout. Little's law: 1000 RPS × ~2 ms ≈ 2 busy connections per pool.

**Partitioning (8 hash partitions) → no measurable speed gain on 1M rows.**
EXPLAIN shows partition pruning: a lookup by `user_id` reads only one partition.
Top N reads all 8 partition indexes and merges them, which is still only a few rows from each.
The value is maintenance: smaller indexes and autovacuum per partition, which matters at 10M rows
and thousands of updates per second.

**PostgreSQL settings** (`docker-compose.yml`): `shared_buffers=384MB` keeps the table and indexes
in memory, `random_page_cost=1.1` (SSD) makes index plans cheaper, `synchronous_commit=off` removes
the wait for the disk flush on commit, frequent autovacuum keeps the visibility map fresh for
Index Only Scans. These were changed together with the schema, so their effect is not measured
separately.

## 7. Problems found during tuning

1. **Generic plan inside `rank_of()`.** In the first "after" run the top 1000 players got 91 RPS
   and 69% errors. A SQL function is planned without the value of `s`, so for
   `count(*) WHERE score > s` Postgres guessed "a third of the table" and chose a Parallel Seq Scan
   (58 ms). Fix: `ORDER BY score DESC LIMIT 10000` in the subquery, now the plan is an
   Index Only Scan for any `s` (0.7 ms). Result: p99 4.5 ms for the top group.
2. **Write ceiling at about 2 000 RPS.** Both the 5000 and the 15000 targets stopped at the same
   number, and the primary CPU was at 200%. This led to micro-batching (section 6).

## 8. What is not reached and the trade-offs

- **Writes at 5000 RPS:** 4 672 RPS reached, p50 1.6 ms, but p99 749 ms (target 50 ms).
  The primary CPU still jumps up to 200%, and k6, the JVM and both databases share one laptop.
  Next steps: more CPU for the primary, a separate machine for k6, or moving the hot leaderboard
  to Redis sorted sets with Postgres as the durable store.
- Rank outside the top 10 000 can be up to 5 s old (`score_rank` refresh interval).
- Reads from the replica can be a few milliseconds behind writes (async replication).
- `synchronous_commit=off`: a crash can lose the last fraction of a second of score updates.
- With the extra index every score update also updates the index (no HOT updates).
- 1M players instead of 10M.

## 9. How to reproduce

```
docker compose down -v && docker compose up -d
docker compose exec -T postgres pg_restore -U lb -d leaderboard < docs/sis3/baseline.dump

# before
mvn spring-boot:run -Dspring-boot.run.arguments=--leaderboard.storage=jdbc

# after
docker compose exec -T postgres psql -U lb -d leaderboard < sql/03_optimize.sql
docker compose exec -T postgres psql -U lb -d leaderboard < sql/04_fix_rank_of.sql
mvn spring-boot:run -Dspring-boot.run.profiles=optimized

cd scripts/k6 && k6 run -q -e RATE=1000 -e DURATION=1m read_rank.js
```
