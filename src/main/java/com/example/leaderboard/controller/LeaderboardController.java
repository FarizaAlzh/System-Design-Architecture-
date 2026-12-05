package com.example.leaderboard.controller;

import com.example.leaderboard.dto.LeaderboardEntry;
import com.example.leaderboard.dto.ScoreUpdateRequest;
import com.example.leaderboard.dto.TopScoresResponse;
import com.example.leaderboard.dto.UserScoreResponse;
import com.example.leaderboard.exception.UserNotFoundException;
import com.example.leaderboard.service.LeaderboardService;
import com.example.leaderboard.service.UserScore;
import com.example.leaderboard.service.ScorePublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1")
public class LeaderboardController {
    private static final int MAX_LIMIT = 100;

    private final LeaderboardService leaderboardService;
    private final ObjectProvider<ScorePublisher> publisher;
    private final boolean asyncWrites;

    public LeaderboardController(LeaderboardService leaderboardService,
                                 ObjectProvider<ScorePublisher> publisher,
                                 @Value("${leaderboard.async-writes:false}") boolean asyncWrites) {
        this.leaderboardService = leaderboardService;
        this.publisher = publisher;
        this.asyncWrites = asyncWrites;
    }

    @PostMapping("/scores")
    public ResponseEntity<?> updateScore(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody ScoreUpdateRequest request
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key header missing");
        }

        if (request == null || request.userId() == null || request.userId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "user_id missing or empty");
        }

        if (request.points() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "points missing");
        }

        if (request.points() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "points must be positive");
        }

        if (asyncWrites) {
            publisher.getObject().publish(idempotencyKey, request.userId(), request.points());
            return ResponseEntity.accepted().body(Map.of("status", "accepted", "event_id", idempotencyKey));
        }

        UserScore userScore = leaderboardService.updateScore(request.userId(), request.points(), idempotencyKey);
        return ResponseEntity.ok(new UserScoreResponse(userScore.userId(), userScore.score(), userScore.rank()));
    }

    @GetMapping("/scores")
    public ResponseEntity<TopScoresResponse> getTopScores(@RequestParam(value = "limit", defaultValue = "10") int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "limit must be between 1 and " + MAX_LIMIT);
        }

        List<UserScore> scores = leaderboardService.getTopN(limit);
        List<LeaderboardEntry> data = scores.stream()
                .map(score -> new LeaderboardEntry(score.rank(), score.userId(), score.score()))
                .toList();

        return ResponseEntity.ok(new TopScoresResponse(data));
    }

    @GetMapping("/scores/{user_id}")
    public ResponseEntity<UserScoreResponse> getUserScore(@PathVariable("user_id") String userId) {
        UserScore userScore = leaderboardService.getUserRank(userId);
        return ResponseEntity.ok(new UserScoreResponse(userScore.userId(), userScore.score(), userScore.rank()));
    }

    @ExceptionHandler(UserNotFoundException.class)
    public ResponseEntity<String> handleUserNotFound(UserNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(exception.getMessage());
    }
}
