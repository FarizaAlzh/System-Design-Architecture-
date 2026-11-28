package com.example.leaderboard.service;

import com.example.leaderboard.exception.UserNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Baseline PostgreSQL version: no extra indexes, no upsert, autocommit.
// Rank = 1 + number of players with a higher score (same as the in-memory version).
public class JdbcLeaderboardService implements LeaderboardService {
    private final JdbcTemplate jdbcTemplate;

    // Idempotency keys are kept in memory, like in SIS #2.
    private final Map<String, UserScore> processedIdempotencyKeys = new ConcurrentHashMap<>();

    public JdbcLeaderboardService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public UserScore updateScore(String userId, int points, String idempotencyKey) {
        UserScore alreadyProcessed = processedIdempotencyKeys.get(idempotencyKey);
        if (alreadyProcessed != null) {
            return alreadyProcessed;
        }

        // Read-modify-write: two parallel updates of one user can lose points.
        List<Integer> current = jdbcTemplate.queryForList(
                "SELECT score FROM leaderboard WHERE user_id = ?", Integer.class, userId);

        int updatedScore;
        if (current.isEmpty()) {
            updatedScore = points;
            jdbcTemplate.update(
                    "INSERT INTO leaderboard (user_id, score) VALUES (?, ?)", userId, updatedScore);
        } else {
            updatedScore = current.get(0) + points;
            jdbcTemplate.update(
                    "UPDATE leaderboard SET score = ? WHERE user_id = ?", updatedScore, userId);
        }

        UserScore userScore = new UserScore(userId, updatedScore, rankOf(updatedScore));
        processedIdempotencyKeys.put(idempotencyKey, userScore);
        return userScore;
    }

    @Override
    public List<UserScore> getTopN(int limit) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT user_id, score FROM leaderboard ORDER BY score DESC LIMIT ?", limit);

        // One count(*) per row: N+1 queries.
        return rows.stream()
                .map(row -> {
                    String userId = (String) row.get("user_id");
                    int score = ((Number) row.get("score")).intValue();
                    return new UserScore(userId, score, rankOf(score));
                })
                .toList();
    }

    @Override
    public UserScore getUserRank(String userId) {
        List<Integer> current = jdbcTemplate.queryForList(
                "SELECT score FROM leaderboard WHERE user_id = ?", Integer.class, userId);
        if (current.isEmpty()) {
            throw new UserNotFoundException("User does not exist");
        }

        int score = current.get(0);
        return new UserScore(userId, score, rankOf(score));
    }

    // Without an index on score this is a full table scan.
    private int rankOf(int score) {
        Long higher = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM leaderboard WHERE score > ?", Long.class, score);
        return (int) (higher == null ? 0 : higher) + 1;
    }
}
