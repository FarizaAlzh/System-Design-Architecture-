package com.example.leaderboard.service;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile("optimized")
public class ScoreEventConsumer {
    private final JdbcTemplate primary;
    private final TransactionTemplate tx;

    public ScoreEventConsumer(JdbcTemplate primary, PlatformTransactionManager transactionManager) {
        this.primary = primary;
        this.tx = new TransactionTemplate(transactionManager);
    }

    // One event = one transaction. The event id is saved in processed_event,
    // so the same event read twice adds the points only once.
    @KafkaListener(topics = ScorePublisher.TOPIC, groupId = "leaderboard")
    public void onEvent(String message) {
        String[] parts = message.split("\\|", 3);
        String eventId = parts[0];
        String userId = parts[1];
        int points = Integer.parseInt(parts[2]);

        tx.executeWithoutResult(status -> {
            int fresh = primary.update(
                    "INSERT INTO processed_event (event_id) VALUES (?) ON CONFLICT DO NOTHING", eventId);
            if (fresh == 1) {
                primary.update("""
                        INSERT INTO leaderboard (user_id, score) VALUES (?, ?)
                        ON CONFLICT (user_id) DO UPDATE SET score = leaderboard.score + EXCLUDED.score
                        """, userId, points);
            }
        });
    }
}
