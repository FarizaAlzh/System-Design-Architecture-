package com.example.leaderboard.service;

import com.example.leaderboard.exception.UserNotFoundException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;

// Writes: batch writer (SIS #3 sync mode) or Kafka (async mode, see the controller).
// Reads: Redis cache first, then the replica behind a circuit breaker and a bulkhead.
public class OptimizedJdbcLeaderboardService implements LeaderboardService {

    private static final int TOP_TTL_SECONDS = 2;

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
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final CircuitBreaker breaker;
    private final Bulkhead bulkhead;

    // The first request with a key does the update, a parallel request with the same key waits for it.
    private final ConcurrentMap<String, CompletableFuture<UserScore>> processedIdempotencyKeys =
            new ConcurrentHashMap<>();

    public OptimizedJdbcLeaderboardService(JdbcTemplate replica, ScoreWriteBatcher writeBatcher,
                                           StringRedisTemplate redis, ObjectMapper mapper,
                                           CircuitBreaker breaker, Bulkhead bulkhead) {
        this.replica = replica;
        this.writeBatcher = writeBatcher;
        this.redis = redis;
        this.mapper = mapper;
        this.breaker = breaker;
        this.bulkhead = bulkhead;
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
        String key = "top:" + limit;
        String cached = redis.opsForValue().get(key);
        if (cached != null) {
            return fromJson(cached);
        }
        try {
            List<UserScore> rows = breaker.executeSupplier(() -> bulkhead.executeSupplier(() -> readTop(limit)));
            String json = toJson(rows);
            redis.opsForValue().set(key, json, Duration.ofSeconds(TOP_TTL_SECONDS));
            redis.opsForValue().set("stale:" + key, json);
            return rows;
        } catch (CallNotPermittedException | BulkheadFullException | DataAccessException exception) {
            // Graceful degradation: replica is down or busy, serve the last good answer.
            String stale = redis.opsForValue().get("stale:" + key);
            if (stale != null) {
                return fromJson(stale);
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "leaderboard is busy, try later");
        }
    }

    @Override
    public UserScore getUserRank(String userId) {
        List<UserScore> rows;
        try {
            rows = breaker.executeSupplier(() -> bulkhead.executeSupplier(() -> replica.query(USER_SQL,
                    (rs, rowNum) -> new UserScore(userId, rs.getInt("score"), rs.getInt("rank")),
                    userId)));
        } catch (CallNotPermittedException | BulkheadFullException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "rank is not available now");
        }
        if (rows.isEmpty()) {
            throw new UserNotFoundException("User does not exist");
        }
        return rows.get(0);
    }

    private List<UserScore> readTop(int limit) {
        return replica.query(TOP_SQL,
                (rs, rowNum) -> new UserScore(rs.getString("user_id"), rs.getInt("score"), rs.getInt("rank")),
                limit);
    }

    private String toJson(List<UserScore> rows) {
        try {
            return mapper.writeValueAsString(rows);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private List<UserScore> fromJson(String json) {
        try {
            return mapper.readValue(json, new TypeReference<List<UserScore>>() {
            });
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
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
