package com.example.leaderboard.service;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Component
@Profile("optimized")
public class ScorePublisher {
    public static final String TOPIC = "score-updates";

    private final KafkaTemplate<String, String> kafka;
    private final RateLimiter rateLimiter;
    private final CircuitBreaker breaker = CircuitBreaker.of("kafka", CircuitBreakerConfig.custom()
            .slidingWindowSize(20)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(5))
            .build());

    public ScorePublisher(KafkaTemplate<String, String> kafka,
                          @Value("${leaderboard.rate-limit-per-second:10000}") int perSecond) {
        this.kafka = kafka;
        this.rateLimiter = RateLimiter.of("post-scores", RateLimiterConfig.custom()
                .limitForPeriod(perSecond)
                .limitRefreshPeriod(Duration.ofSeconds(1))
                .timeoutDuration(Duration.ZERO)
                .build());
    }

    public void publish(String eventId, String userId, int points) {
        if (eventId.contains("|") || userId.contains("|")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "| is not allowed");
        }
        if (!rateLimiter.acquirePermission()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "too many requests");
        }
        String message = eventId + "|" + userId + "|" + points;
        try {
            breaker.executeRunnable(() -> send(userId, message));
        } catch (CallNotPermittedException | IllegalStateException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "kafka is not available, try later");
        }
    }

    // acks=all: the call returns only after Kafka has the message on enough brokers.
    private void send(String userId, String message) {
        try {
            kafka.send(TOPIC, userId, message).get(2, TimeUnit.SECONDS);
        } catch (Exception exception) {
            throw new IllegalStateException("kafka send failed", exception);
        }
    }
}
