package com.example.leaderboard.config;

import com.example.leaderboard.service.JdbcLeaderboardService;
import com.example.leaderboard.service.LeaderboardService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Set;

/**
 * Chooses the LeaderboardService implementation by the property leaderboard.storage.
 *
 * memory (default): InMemoryLeaderboardService. It is a @Service, so Spring creates it
 *                   by component scan; this class does not touch it.
 * jdbc:             JdbcLeaderboardService. It is @Primary, so it is injected instead of
 *                   the in-memory bean (which still exists but is not used).
 */
@Configuration
public class LeaderboardConfig {
    private static final Set<String> ALLOWED_STORAGE = Set.of("memory", "jdbc");

    public LeaderboardConfig(@Value("${leaderboard.storage:memory}") String storage) {
        if (!ALLOWED_STORAGE.contains(storage)) {
            throw new IllegalStateException(
                    "Unknown leaderboard.storage='" + storage + "', allowed: " + ALLOWED_STORAGE);
        }
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "leaderboard.storage", havingValue = "jdbc")
    public LeaderboardService jdbcLeaderboardService(JdbcTemplate jdbcTemplate) {
        return new JdbcLeaderboardService(jdbcTemplate);
    }
}
