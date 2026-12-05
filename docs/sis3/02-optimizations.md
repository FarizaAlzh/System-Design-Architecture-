# SIS #3: what was changed and why

Baseline problems (from `01-baseline/`):
- rank = `count(*) WHERE score > ?` → Parallel Seq Scan of all 1M rows, 47–57 ms per query;
- top 10 = full scan + sort (65 ms) + 10 more full scans for the ranks (11 scans per request);
- every write = SELECT + UPDATE + full scan for the rank, read-modify-write can lose points;
- the database saturates at about 24 RPS for rank and writes, 2–3 RPS for top 10;
- slow queries hold the 10 pool connections, other requests wait 30 s and fail.

Run the optimized version: `sql/03_optimize.sql` + `--spring.profiles.active=optimized`.
The baseline mode (`--leaderboard.storage=jdbc`) is still in the code.

## 1. Index `(score DESC, user_id)`

Top N reads the first N index entries instead of the whole table:
Limit → Merge Append → Index Only Scan (`Heap Fetches: 0`).
`user_id` in the index makes the order stable and lets Postgres answer from the index only.

Cost: every score update also updates this index (no HOT updates), so a write is a bit more expensive.

## 2. Top N in one query

```sql
SELECT user_id, score, rank() OVER (ORDER BY score DESC)
FROM (SELECT user_id, score FROM leaderboard ORDER BY score DESC, user_id LIMIT ?) top
```

All players with a higher score are inside these N rows, so `rank()` gives the exact rank.
1 query instead of 11 (no N+1).

## 3. Rank: `score_rank` view + `rank_of()`

`score_rank` keeps one row per distinct score: how many players have this score or more
(about 960 rows for 1M players). Rank lookup = one index lookup in this small view.

- If 10 000 or more players are above → rank from `score_rank` (O(log n)).
- If fewer → exact `count(*)` by the index (at most about 10 000 index entries).

So the top players always get a real-time rank, and the rest get a rank that is at most
`leaderboard.rank-refresh-ms` (5 s) old. The view is rebuilt with
`REFRESH MATERIALIZED VIEW CONCURRENTLY` (about 140 ms on 1M rows), readers are not blocked.

Cost: rank outside the top 10 000 is eventually consistent.

Found in the first "after" run: players from the top 1000 got 91 RPS and 69% errors.
A SQL function is planned without knowing the value of `s`, so for `count(*) WHERE score > s`
Postgres guessed "a third of the table" and chose a Parallel Seq Scan (58 ms).
Fix (`sql/04_fix_rank_of.sql`): `ORDER BY score DESC LIMIT 10000` in the subquery,
now the plan is an Index Only Scan for any `s` (0.7 ms).

## 4. Atomic upsert

```sql
INSERT ... ON CONFLICT (user_id) DO UPDATE SET score = leaderboard.score + EXCLUDED.score
RETURNING score
```

One statement instead of SELECT + INSERT/UPDATE. The row lock is taken inside Postgres,
so parallel updates of one player never lose points (test: 8 clients × 500 updates → score 4000).
The upsert and the rank are one round trip (CTE).

Idempotency: a parallel request with the same key now waits for the first one
instead of adding points a second time.

## 4b. Micro-batching of writes (`ScoreWriteBatcher`)

Found in the "after" run: writes stopped at about 2000 RPS for both 5000 and 15000 RPS targets,
the primary was at 200% CPU (its limit is 2 CPUs) while the replica was almost idle.
Each write was its own transaction: commit, two index updates, WAL record.

Now a request puts its update into a queue, and 4 writer threads take everything that is waiting
(up to 500) and write it with one statement:

```sql
WITH input AS (SELECT * FROM unnest(?::varchar[], ?::int[]) AS t(user_id, points)),
up AS (INSERT INTO leaderboard (user_id, score) SELECT user_id, points FROM input ORDER BY user_id
       ON CONFLICT (user_id) DO UPDATE SET score = leaderboard.score + EXCLUDED.score
       RETURNING user_id, score)
SELECT ... FROM up LEFT JOIN LATERAL (rank lookup in score_rank) ...
```

- under low load a batch has 1 row, so there is no extra waiting;
- under high load one commit covers hundreds of updates;
- updates of one user in one batch are summed first (ON CONFLICT cannot touch a row twice);
- rows are sorted by `user_id`, so parallel batches lock rows in the same order (no deadlocks);
- the rank for the whole batch is one join to `score_rank`, `rank_of()` only for the top players.

Local test on 2 CPUs: single-row upserts about 2 500/s, batches of 500 with 4 writers about 20 700 rows/s.

Cost: if two requests for the same user are in one batch, both get the score after both updates.

## 5. Hash partitioning by `user_id` (8 partitions)

- lookup and upsert by `user_id` touch one partition (partition pruning in EXPLAIN);
- each partition has its own smaller indexes;
- autovacuum works on each partition separately, which matters with thousands of updates per second.

Top N reads all 8 partition indexes and merges them (Merge Append), which is still only a few rows
from each. On 1M rows partitioning gives little speed by itself; its main value is
maintenance at 10M rows.

## 6. Read replica

`postgres-replica` is a streaming replica of the primary (`pg_basebackup -R`).
Top N and rank are read from the replica, writes and the view refresh go to the primary.
Reads and writes no longer compete for the same 2 CPUs.

Cost: a read can be a few milliseconds behind the last write (async replication).

## 7. Connection pools (HikariCP)

Two pools: primary and replica, 20 connections each, `connection-timeout` 2 s.
By Little's law, 5000 RPS × ~2 ms per query ≈ 10 busy connections, so 20 leaves headroom.
A 2 s timeout fails fast instead of keeping requests in a queue for 30 s.

## 8. PostgreSQL settings (`docker-compose.yml`)

| Setting | Value | Why |
|---|---|---|
| shared_buffers | 384MB | the whole table and indexes stay in memory |
| effective_cache_size | 1GB | the planner knows the data is cached |
| random_page_cost | 1.1 | SSD: index scans are cheap |
| synchronous_commit | off | a commit does not wait for the disk flush; a crash can lose the last fraction of a second of score updates |
| max_wal_size, checkpoint_timeout | 2GB, 15min | fewer checkpoints under heavy writes |
| autovacuum_* | naptime 10s, scale 0.02 | dead rows are cleaned often, the visibility map stays fresh for Index Only Scans |
