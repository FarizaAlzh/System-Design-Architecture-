package com.example.leaderboard.service;

import com.example.leaderboard.exception.UserNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

// Optimized PostgreSQL version (schema: sql/03_optimize.sql).
// Writes go to the primary in batches (ScoreWriteBatcher), reads go to the read replica.
public class OptimizedJdbcLeaderboardService implements LeaderboardService {

    // Index scan of the first N rows; rank() inside these rows is the exact rank.
    private static final String TOP_SQL = """
            SELECT user_id, score, rank() OVER (ORDER BY score DESC) AS rank
            FROM (SELECT user_id, score FROM leaderboard
                  ORDER BY score DESC, user_id LIMIT ?) top
            ORDER BY score DESC, user_id
            """;

    private static final int WRITE_TIMEOUT_SECONDS = 5;

    private static final String USER_SQL =
            "SELECT score, rank_of(score) AS rank FROM leaderboard WHERE user_id = ?";

    private final JdbcTemplate replica;
    private final ScoreWriteBatcher writeBatcher;

    // The first request with a key does the update, a parallel request with the same key waits for it.
    private final ConcurrentMap<String, CompletableFuture<UserScore>> processedIdempotencyKeys =
            new ConcurrentHashMap<>();

    public OptimizedJdbcLeaderboardService(JdbcTemplate replica, ScoreWriteBatcher writeBatcher) {
        this.replica = replica;
        this.writeBatcher = writeBatcher;
    }

    @Override
    public UserScore updateScore(String userId, int points, String idempotencyKey) {
        CompletableFuture<UserScore> mine = new CompletableFuture<>();
        CompletableFuture<UserScore> existing = processedIdempotencyKeys.putIfAbsent(idempotencyKey, mine);
        if (existing != null) {
            return waitFor(existing);
        }

        try {
            UserScore userScore = waitFor(writeBatcher.submit(userId, points)
                    .orTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            mine.complete(userScore);
            return userScore;
        } catch (RuntimeException exception) {
            processedIdempotencyKeys.remove(idempotencyKey, mine);
            mine.completeExceptionally(exception);
            throw exception;
        }
    }

    @Override
    public List<UserScore> getTopN(int limit) {
        return replica.query(TOP_SQL,
                (rs, rowNum) -> new UserScore(rs.getString("user_id"), rs.getInt("score"), rs.getInt("rank")),
                limit);
    }

    @Override
    public UserScore getUserRank(String userId) {
        List<UserScore> rows = replica.query(USER_SQL,
                (rs, rowNum) -> new UserScore(userId, rs.getInt("score"), rs.getInt("rank")),
                userId);
        if (rows.isEmpty()) {
            throw new UserNotFoundException("User does not exist");
        }
        return rows.get(0);
    }

    private static UserScore waitFor(CompletableFuture<UserScore> future) {
        try {
            return future.join();
        } catch (CompletionException exception) {
            if (exception.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw exception;
        }
    }
}
