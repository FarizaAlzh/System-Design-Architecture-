package com.example.leaderboard.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

// Rebuilds score_rank every few seconds. CONCURRENTLY: readers are not blocked during the refresh.
public class ScoreRankRefresher {
    private static final Logger log = LoggerFactory.getLogger(ScoreRankRefresher.class);

    private final JdbcTemplate primary;

    public ScoreRankRefresher(JdbcTemplate primary) {
        this.primary = primary;
    }

    @Scheduled(fixedDelayString = "${leaderboard.rank-refresh-ms:5000}")
    public void refresh() {
        try {
            primary.execute("REFRESH MATERIALIZED VIEW CONCURRENTLY score_rank");
        } catch (RuntimeException exception) {
            log.warn("score_rank refresh failed: {}", exception.getMessage());
        }
    }
}
