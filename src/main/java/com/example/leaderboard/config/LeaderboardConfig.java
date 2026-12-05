package com.example.leaderboard.config;

import com.example.leaderboard.service.InMemoryLeaderboardService;
import com.example.leaderboard.service.JdbcLeaderboardService;
import com.example.leaderboard.service.LeaderboardService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Set;

// leaderboard.storage: memory (default), jdbc (baseline) or optimized (profile "optimized")
@Configuration
public class LeaderboardConfig {
    private static final Set<String> ALLOWED_STORAGE = Set.of("memory", "jdbc", "optimized");

    public LeaderboardConfig(@Value("${leaderboard.storage:memory}") String storage) {
        if (!ALLOWED_STORAGE.contains(storage)) {
            throw new IllegalStateException(
                    "Unknown leaderboard.storage='" + storage + "', allowed: " + ALLOWED_STORAGE);
        }
    }

    @Bean
    @ConditionalOnProperty(name = "leaderboard.storage", havingValue = "memory", matchIfMissing = true)
    public LeaderboardService inMemoryLeaderboardService() {
        return new InMemoryLeaderboardService();
    }

    @Bean
    @ConditionalOnProperty(name = "leaderboard.storage", havingValue = "jdbc")
    public LeaderboardService jdbcLeaderboardService(JdbcTemplate jdbcTemplate) {
        return new JdbcLeaderboardService(jdbcTemplate);
    }
}
