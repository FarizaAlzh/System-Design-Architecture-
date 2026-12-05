package com.example.leaderboard.config;

import com.example.leaderboard.service.LeaderboardService;
import com.example.leaderboard.service.OptimizedJdbcLeaderboardService;
import com.example.leaderboard.service.ScoreRankRefresher;
import com.example.leaderboard.service.ScoreWriteBatcher;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

// Profile "optimized": two connection pools (primary and read replica)
// and a background refresh of the score_rank view.
@Configuration
@Profile("optimized")
@EnableScheduling
public class OptimizedConfig {

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties primaryDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource.hikari")
    public HikariDataSource primaryDataSource(
            @Qualifier("primaryDataSourceProperties") DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean
    @ConfigurationProperties("leaderboard.replica")
    public DataSourceProperties replicaDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @ConfigurationProperties("leaderboard.replica.hikari")
    public HikariDataSource replicaDataSource(
            @Qualifier("replicaDataSourceProperties") DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "leaderboard.storage", havingValue = "optimized")
    public ScoreWriteBatcher scoreWriteBatcher(
            JdbcTemplate primaryJdbcTemplate,
            @Value("${leaderboard.write-batch.threads:4}") int threads,
            @Value("${leaderboard.write-batch.max-size:500}") int maxSize,
            @Value("${leaderboard.write-batch.queue-capacity:50000}") int queueCapacity) {
        return new ScoreWriteBatcher(primaryJdbcTemplate, threads, maxSize, queueCapacity);
    }

    @Bean
    @ConditionalOnProperty(name = "leaderboard.storage", havingValue = "optimized")
    public LeaderboardService optimizedLeaderboardService(
            @Qualifier("replicaDataSource") HikariDataSource replicaDataSource,
            ScoreWriteBatcher scoreWriteBatcher) {
        return new OptimizedJdbcLeaderboardService(new JdbcTemplate(replicaDataSource), scoreWriteBatcher);
    }

    @Bean
    @ConditionalOnProperty(name = "leaderboard.storage", havingValue = "optimized")
    public ScoreRankRefresher scoreRankRefresher(JdbcTemplate primaryJdbcTemplate) {
        return new ScoreRankRefresher(primaryJdbcTemplate);
    }
}
