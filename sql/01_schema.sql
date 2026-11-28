-- Baseline schema from SIS #1. Only the primary key, no other indexes.
CREATE TABLE leaderboard (
  user_id varchar(36) PRIMARY KEY,
  score   int NOT NULL
);
