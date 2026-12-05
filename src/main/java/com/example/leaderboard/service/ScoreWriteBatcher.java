package com.example.leaderboard.service;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

// Micro-batching of score updates.
// Requests put their update into a queue; writer threads take everything that is waiting
// (up to maxBatchSize) and write it with one statement. Under low load a batch has 1 row,
// so there is no extra delay; under high load one commit covers hundreds of updates.
public class ScoreWriteBatcher implements AutoCloseable {

    private static final String BATCH_UPSERT_SQL = """
            WITH input AS (
              SELECT * FROM unnest(?::varchar[], ?::int[]) AS t(user_id, points)
            ), up AS (
              INSERT INTO leaderboard (user_id, score)
              SELECT user_id, points FROM input ORDER BY user_id
              ON CONFLICT (user_id) DO UPDATE SET score = leaderboard.score + EXCLUDED.score
              RETURNING user_id, score
            )
            SELECT up.user_id, up.score,
                   CASE WHEN r.ge_count >= 10000 THEN 1 + r.ge_count
                        ELSE rank_of(up.score) END AS rank
            FROM up
            LEFT JOIN LATERAL (SELECT ge_count FROM score_rank
                               WHERE score_rank.score > up.score
                               ORDER BY score_rank.score LIMIT 1) r ON true
            """;

    private record Pending(String userId, int points, CompletableFuture<UserScore> result) {
    }

    private final JdbcTemplate primary;
    private final int maxBatchSize;
    private final BlockingQueue<Pending> queue;
    private final ExecutorService writers;
    private volatile boolean running = true;

    public ScoreWriteBatcher(JdbcTemplate primary, int writerThreads, int maxBatchSize, int queueCapacity) {
        this.primary = primary;
        this.maxBatchSize = maxBatchSize;
        this.queue = new LinkedBlockingQueue<>(queueCapacity);
        this.writers = Executors.newFixedThreadPool(writerThreads, runnable -> {
            Thread thread = new Thread(runnable, "score-writer");
            thread.setDaemon(true);
            return thread;
        });
        for (int i = 0; i < writerThreads; i++) {
            writers.submit(this::writeLoop);
        }
    }

    public CompletableFuture<UserScore> submit(String userId, int points) {
        Pending pending = new Pending(userId, points, new CompletableFuture<>());
        if (!queue.offer(pending)) {
            pending.result().completeExceptionally(new IllegalStateException("write queue is full"));
        }
        return pending.result();
    }

    private void writeLoop() {
        List<Pending> batch = new ArrayList<>(maxBatchSize);
        while (running) {
            try {
                Pending first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, maxBatchSize - 1);
                write(batch);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } finally {
                batch.clear();
            }
        }
    }

    private void write(List<Pending> batch) {
        // One row per user (ON CONFLICT cannot update the same row twice in one statement).
        // Sorted by user_id: parallel batches lock rows in the same order, so no deadlocks.
        Map<String, Integer> pointsByUser = new TreeMap<>();
        for (Pending pending : batch) {
            pointsByUser.merge(pending.userId(), pending.points(), Integer::sum);
        }
        String[] userIds = pointsByUser.keySet().toArray(new String[0]);
        Integer[] points = pointsByUser.values().toArray(new Integer[0]);

        try {
            Map<String, UserScore> results = new HashMap<>();
            primary.query(connection -> {
                PreparedStatement statement = connection.prepareStatement(BATCH_UPSERT_SQL);
                statement.setArray(1, connection.createArrayOf("varchar", userIds));
                statement.setArray(2, connection.createArrayOf("int4", points));
                return statement;
            }, rs -> {
                String userId = rs.getString("user_id");
                results.put(userId, new UserScore(userId, rs.getInt("score"), rs.getInt("rank")));
            });

            for (Pending pending : batch) {
                UserScore userScore = results.get(pending.userId());
                if (userScore != null) {
                    pending.result().complete(userScore);
                } else {
                    pending.result().completeExceptionally(
                            new IllegalStateException("no result for " + pending.userId()));
                }
            }
        } catch (RuntimeException exception) {
            for (Pending pending : batch) {
                pending.result().completeExceptionally(exception);
            }
        }
    }

    @Override
    public void close() {
        running = false;
        writers.shutdownNow();
    }
}
