# SIS #4: failure tests

Run each test while `ramp_write.js` or the read test is running.
For each test write: what I broke, what the app did, the counts.

| # | What I break | Command | What I expect | What happened (fill in) |
|---|---|---|---|---|
| 1 | One app pod | `kubectl delete pod <name>` | k6 errors are small, the other pod serves, a new pod starts | TODO |
| 2 | One Kafka broker | `docker stop leaderboard-kafka-2` | writes still return 202 (replication 3, min.insync 2) | TODO |
| 3 | Two Kafka brokers | `docker stop leaderboard-kafka-3` | writes return 503 after the breaker opens | TODO |
| 4 | Replica database | `docker stop leaderboard-replica` | top list still returns 200 from cache, rank returns 503 | TODO |
| 5 | Poison message | see below | message goes to `score-updates.DLT` after 3 retries | TODO |

Start everything again after each test with `docker start <name>`.

## Test 5: poison message

Send a broken message to the topic:

    docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-producer.sh \
      --bootstrap-server kafka-1:9092 --topic score-updates
    > broken message
    > (Ctrl+C)

Then read the dead letter topic:

    docker compose exec -T kafka-1 /opt/kafka/bin/kafka-console-consumer.sh \
      --bootstrap-server kafka-1:9092 --topic score-updates.DLT --from-beginning --max-messages 1
