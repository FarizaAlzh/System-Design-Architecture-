package com.example.leaderboard.service;

import com.example.leaderboard.exception.UserNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SIS #3, step 1 (baseline): PostgreSQL implementation, naive ON PURPOSE.
 *
 * Schema: sql/01_schema.sql (user_id varchar(36) PRIMARY KEY, score int), no other indexes.
 * No upsert, no extra indexes, no cache, no explicit transactions (autocommit per statement).
 * Each later step of docs/sis3/00-plan.md changes exactly one thing here.
 *
 * Rank = competition ranking, same as InMemoryLeaderboardService:
 * 1 + number of players with a strictly higher score; equal scores share a rank.
 */
public class JdbcLeaderboardService implements LeaderboardService {
    private final JdbcTemplate jdbcTemplate;

    // Idempotency in memory, as in SIS #2 (decision D8). Not stored in the database.
    // The methods are NOT synchronized: synchronizing them would serialize all writes in one JVM
    // and hide the lost-update problem that step 2 measures. Because of that, two concurrent requests
    // with the SAME key can both pass the check (check-then-act). Load tests use unique keys.
    private final Map<String, UserScore> processedIdempotencyKeys = new ConcurrentHashMap<>();

    public JdbcLeaderboardService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Read-modify-write in application code: SELECT, compute, then INSERT or UPDATE,
     * then a count(*) for the rank in the response.
     *
     * Changed by:
     *   step 2 - one atomic INSERT ... ON CONFLICT DO UPDATE instead of SELECT + INSERT/UPDATE;
     *   step 3 - user_id becomes uuid;
     *   step 4 - no rank in the POST response (the count(*) goes away);
     *   step 5 - season_id in the queries.
     */
    @Override
    public UserScore updateScore(String userId, int points, String idempotencyKey) {
        UserScore alreadyProcessed = processedIdempotencyKeys.get(idempotencyKey);
        if (alreadyProcessed != null) {
            return alreadyProcessed;
        }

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

    /**
     * ORDER BY score DESC LIMIT ? (full scan + sort without an index),
     * then one count(*) per returned row for its rank.
     *
     * Changed by:
     *   step 5 - WHERE season_id = ?;
     *   step 6 - the index (season_id, score DESC, user_id) changes the plan, not this code;
     *   step 9 - read-only transaction, routed to the replica.
     */
    @Override
    public List<UserScore> getTopN(int limit) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT user_id, score FROM leaderboard ORDER BY score DESC LIMIT ?", limit);

        return rows.stream()
                .map(row -> {
                    String userId = (String) row.get("user_id");
                    int score = ((Number) row.get("score")).intValue();
                    return new UserScore(userId, score, rankOf(score));
                })
                .toList();
    }

    /**
     * SELECT score by primary key, then count(*) for the rank.
     *
     * Changed by:
     *   step 3 - user_id becomes uuid;
     *   step 5 - WHERE season_id = ?;
     *   step 6 - the index changes the plan of the count(*), not this code;
     *   step 9 - read-only transaction, routed to the replica.
     */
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

    /**
     * Competition ranking: 1 + number of players with a strictly higher score.
     * Without an index on score this is a full table scan on every call.
     *
     * Changed by:
     *   step 5 - WHERE season_id = ?;
     *   step 6 - the index turns it into an Index Only Scan (still O(rank)).
     */
    private int rankOf(int score) {
        Long higher = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM leaderboard WHERE score > ?", Long.class, score);
        return (int) (higher == null ? 0 : higher) + 1;
    }
}
