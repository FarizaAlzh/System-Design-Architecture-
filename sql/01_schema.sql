-- SIS #3, step 1: schema from SIS #1 as is (docs/sis1-design.md, "Leaderboard DB table").
-- No indexes other than the primary key.
CREATE TABLE leaderboard (
  user_id varchar(36) PRIMARY KEY,
  score   int NOT NULL
);
