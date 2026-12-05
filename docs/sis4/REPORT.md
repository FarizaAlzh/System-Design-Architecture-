# SIS #4: Scale-out and resilience

Service: game leaderboard. Targets from SIS #1: 5 000 writes/s, 2 000 reads/s, p99 < 50 ms.

## 1. What I changed

| Part | What I did | Where |
|---|---|---|
| Write path | `POST /v1/scores` puts the event into Kafka and returns `202`. A consumer writes it to PostgreSQL | `ScorePublisher`, `ScoreEventConsumer`, controller |
| No double points | the event id (Idempotency-Key) is saved in `processed_event` in the same transaction as the score | `sql/05_async.sql`, consumer |
| Cache | top-10 is cached in Redis for 2 s | `OptimizedJdbcLeaderboardService` |
| Circuit breaker | opens when the replica or Kafka fails often | Resilience4j in the service and publisher |
| Bulkhead | max 50 parallel reads to the replica | `OptimizedConfig` |
| Rate limiter | max 10 000 POST per second, then `429` | `ScorePublisher` |
| Timeouts | Kafka send 2 s, DB connection 0.5 s | `ScorePublisher`, `application-optimized.yml` |
| Retry + DLQ | 3 retries, then `score-updates.DLT` | `KafkaConfig` |
| Graceful degradation | if the replica is down, top-10 comes from the last good answer | `getTopN` |
| Kubernetes | Deployment (2 pods), Service, HPA (CPU 60%, 2 to 6 pods), probes, preStop | `k8s/` |

## 2. Design decisions

- **202 instead of the rank.** The rank is not known at the moment of the request, because the consumer writes later. The user gets `202` and the new rank a bit later. This is the trade-off of async writes.
- **Key = user_id.** All events of one player go to one partition, so they stay in order.
- **Kafka `acks=all` + idempotent producer.** A `202` means the broker has the message on at least 2 copies.
- **Dedup by event id.** Kafka gives "at least once", so the consumer must ignore a repeated event.
- **Redis TTL 2 s.** Top-10 can be up to 2 s old. For this game it is fine.
- **Rank is not cached.** A rank changes with every write, so a cache would be wrong too often. The rank still uses the replica and the breaker.

## 3. Results

TODO: fill in after the runs. Put the k6 output files into `docs/sis4/results/`.

### 3.1 Baseline (SIS #3 version, before this step)

| Target | RPS | p50 | p95 | p99 | Errors |
|---|---|---|---|---|---|
| 5 000 writes/s | 4 275 | 7.25 ms | 381 ms | 1.15 s | 0% (42 734 dropped) |

File: `baseline-write-5000.txt`.

### 3.2 Async writes (Kafka)

| Target | RPS | p50 | p95 | p99 | Errors | Consumer lag |
|---|---|---|---|---|---|---|
| 5 000 writes/s | TODO | TODO | TODO | TODO | TODO | TODO |

### 3.3 Reads (cache on vs off)

| Test | p50 | p99 | Cache hit ratio |
|---|---|---|---|
| top-10, cache on | TODO | TODO | TODO |
| top-10, cache off | TODO | TODO | 0% |

### 3.4 HPA scale-out (`scripts/k6/ramp_write.js`)

| Time | Pods | CPU % | p99 | Note |
|---|---|---|---|---|
| start | 2 | TODO | TODO | |
| TODO | TODO | TODO | TODO | |

How long it took from high CPU to the new pod being Ready: TODO.

### 3.5 Failure tests

See `failure-tests.md`. Copy the table with the results here.

## 4. Bottleneck analysis

Answer these in your own words, with numbers:

1. Which part was the first to reach its limit: the app pods (CPU), the database, Kafka, or my laptop?
2. Look at `docker stats` and `kubectl top pods`. Did the CPU reach the limit? Was there throttling?
3. What did the consumer lag look like? Did it grow or stay flat?
4. Which step gave the biggest gain, and why?
5. What would I do next (for example: more partitions, a bigger batch, a faster DB)?

TODO: write the answers.

## 5. Limitations

- Everything runs on one laptop: k6, the app pods, PostgreSQL, Kafka and Redis share 8 cores. The HPA numbers are not a real cluster.
- Redis is one instance. If it is down, the top-10 endpoint returns an error.
- There are no unit tests for the consumer and the publisher yet.
- The Kubernetes app reaches Docker services through `host.docker.internal`. This works on Docker Desktop only.
