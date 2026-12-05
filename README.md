# System-Design-Architecture
## Game Leaderboard

This is a small service for a game leaderboard. Players get points, and the service shows
the top players and the rank of each player.

I built the same service in two ways:
- REST over HTTP with JSON (port 8080)
- gRPC with a binary format called protobuf (port 9090)

Both ways use the same code inside. Points added with one way are seen with the other way.

## What the service can do

1. Add points to a player
2. Show the top N players
3. Show the rank of one player

## API

### REST (port 8080)

- `POST /v1/scores` adds points. Body: `{"user_id": "mary", "points": 5}`.
  You must send a header `Idempotency-Key` with a unique text.
- `GET /v1/scores?limit=10` shows the top players (limit from 1 to 100).
- `GET /v1/scores/{user_id}` shows one player's score and rank.

### gRPC (port 9090)

- `leaderboard.v1.Leaderboard/UpdateScore` adds points.
- `leaderboard.v1.Leaderboard/GetTopScores` shows the top players.
- `leaderboard.v1.Leaderboard/GetUserScore` shows one player's score and rank.

The contract is in the file `src/main/proto/leaderboard.proto`.

## Current results (one run of the app)

These results are from one run of the app. The data is in memory, so the numbers change after a restart.

### Top players (REST, port 8080)

| Rank | User | Score |
|---|---|---|
| 1 | bob | 20 |
| 2 | alice | 15 |
| 3 | carol | 10 |

The same data is returned by gRPC (port 9090). Carol was added through gRPC, and alice through REST. Both ports show both players, so they use one shared storage.

## Idempotency check

Sometimes the network is slow, and the client sends the same request again.
With the same key, the service does not add the points a second time.

| Step | Port | Key | Request | Result |
|---|---|---|---|---|
| First call | REST 8080 | demo-c1 | alice +5 | score 10 → 15 |
| Same key again | REST 8080 | demo-c1 | alice +5 | score stays 15 |
| First call | gRPC 9090 | grpc-c2 | carol +3 | score 7 → 10 |
| Same key again | gRPC 9090 | grpc-c2 | carol +3 | score stays 10 |

The full earlier check is in `docs/idempotency-check.txt`.

## Error checks

| Check | Port | Result |
|---|---|---|
| Request without `Idempotency-Key` header | REST 8080 | 400 Bad Request |
| Unknown user (`nobody`) | REST 8080 | 404 Not Found |
| Unknown user (`nobody`) | gRPC 9090 | NotFound: "User does not exist" |

## Tests

Run all automatic tests with:
mvn clean test


| Test class | What it checks |
|---|---|
| InMemoryLeaderboardServiceTest (3 tests) | Same key adds points once, tied players get the same rank, top list is sorted |
| LeaderboardGrpcServiceTest (6 tests) | Repeated key over gRPC adds points once, bad points give INVALID_ARGUMENT, empty key gives INVALID_ARGUMENT, unknown user gives NOT_FOUND, limit 0 and limit 101 give INVALID_ARGUMENT |
| PayloadSizeTest (1 test) | Size of the same message in protobuf and JSON |

Expected result: 10 tests, 0 failures, 0 errors.

Client retry and timeout logic is not covered by automatic tests. I checked the idempotency through gRPC manually with grpcurl.

## Storage

The storage is chosen with `leaderboard.storage` in `application.yml`:
- `memory` (default): data in memory, lost after restart.
- `jdbc`: PostgreSQL, baseline version (SIS #3 "before").
- `optimized`: PostgreSQL, optimized version with a read replica (SIS #3 "after").

Run with PostgreSQL:

```
docker compose up -d
docker compose exec -T postgres psql -U lb -d leaderboard < sql/01_schema.sql
docker compose exec -T postgres psql -U lb -d leaderboard -v rows=1000000 < sql/02_seed.sql
mvn spring-boot:run -Dspring-boot.run.arguments=--leaderboard.storage=jdbc
```

Optimized version (after the baseline data is loaded):

```
docker compose exec -T postgres psql -U lb -d leaderboard < sql/03_optimize.sql
mvn spring-boot:run -Dspring-boot.run.profiles=optimized
```

## Limits of this version

- Players are identified only by `user_id`. A display name is not stored.
- Idempotency keys are kept in memory, are never deleted and are lost after a restart.
- In-memory storage uses `synchronized`, so only one change happens at a time.
- The baseline PostgreSQL version has no index on `score`, the rank is a `count(*)`
  over the whole table, and the update is read-modify-write (two parallel updates
  of one player can lose points). The optimized version fixes this.
- In the optimized version, the rank of players outside the top 10 000 can be
  up to 5 seconds old, and reads from the replica can be slightly behind writes.

## SIS #3: database tuning

Baseline results (1M players, PostgreSQL 16 in Docker, k6 on the same Mac)
are in `docs/sis3/01-baseline/`. The changes are described in
`docs/sis3/02-optimizations.md`, the before/after results and
the explanation of every gain are in `docs/sis3/03-report.md`.

## Speed test results

I sent 1000 requests with each way. The full results are in `docs/results.md`.

| Way | Tool | Median (p50) | 99% of requests (p99) |
|---|---|---|---|
| REST (8080) | curl | 0.88 ms | 1.33 ms |
| gRPC (9090) | grpcurl | 14.00 ms | 26.00 ms |

The gRPC numbers are higher, but this is not only because of gRPC.
The tool `grpcurl` starts again for every request and reads the proto file each time.
So the numbers show the whole test, not only the protocol.

Client timeout is set to 2000 ms for now. It is not yet tuned to the 50 ms target.

## Message size

The same data (user alice, 10 points):
- JSON: 31 bytes
- Protobuf: 9 bytes

Protobuf is smaller. The size is only the message body. Headers are not included.

## What I learned

- gRPC messages are smaller than JSON messages
- Measuring is not simple. The way you measure changes the result
- A retry is only safe when the same request has the same key

## SIS #4: scale-out and resilience

- Report: `docs/sis4/REPORT.md`
- Failure tests: `docs/sis4/failure-tests.md` (not run yet)
- Write path: `POST /v1/scores` goes to Kafka and returns `202` (profile `optimized`, `leaderboard.async-writes: true`)
- Start order: `scripts/run-all.sh`, then the load tests from the report

### Result

The target of 5 000 writes/s was not reached on this laptop (8 cores, everything in one Docker and kind setup).

| Test | Result |
|---|---|
| 5 000 writes/s, 1 min | 33.9 requests/s, 91.7% failed, p99 about 60 s (k6 timeout) |
| 500 writes/s, 1 min (2 runs) | 61 to 86 requests/s, 70 to 76% failed, p99 31 to 36 s |
| 200 writes/s, 1 min | timeouts from the start, summary not saved |
| Kafka alone (`acks=all`) | 682 records/s, average 457 ms, p99 617 ms |

Main bottleneck: the HTTP request waits for the Kafka ack (`.get(2, SECONDS)`), and the brokers answer slowly on this laptop. Request threads stay busy, so the health probes time out and the pods restart. The HPA did scale from 2 to 5 pods, but new pods could not start for a while because of memory requests.

Not done yet: send to Kafka without waiting for the ack, and move the actuator probes to port 9090. Details and numbers are in `docs/sis4/REPORT.md`.
