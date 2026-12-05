-- Optimized schema. Moves the data from the baseline table into it.
-- Usage: psql -f sql/03_optimize.sql   (run once, after the baseline data is loaded)

\timing on

BEGIN;

ALTER TABLE leaderboard RENAME TO leaderboard_baseline;
ALTER INDEX leaderboard_pkey RENAME TO leaderboard_baseline_pkey;

-- 1. Hash partitioning by user_id: 8 smaller tables instead of one big table.
--    A lookup or an upsert by user_id touches only one partition,
--    and autovacuum works on each partition separately.
CREATE TABLE leaderboard (
  user_id varchar(36) NOT NULL,
  score   int         NOT NULL,
  PRIMARY KEY (user_id)
) PARTITION BY HASH (user_id);

CREATE TABLE leaderboard_p0 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 0);
CREATE TABLE leaderboard_p1 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 1);
CREATE TABLE leaderboard_p2 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 2);
CREATE TABLE leaderboard_p3 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 3);
CREATE TABLE leaderboard_p4 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 4);
CREATE TABLE leaderboard_p5 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 5);
CREATE TABLE leaderboard_p6 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 6);
CREATE TABLE leaderboard_p7 PARTITION OF leaderboard FOR VALUES WITH (MODULUS 8, REMAINDER 7);

INSERT INTO leaderboard (user_id, score)
SELECT user_id, score FROM leaderboard_baseline;

DROP TABLE leaderboard_baseline;

-- 2. Index for top N and rank. score DESC matches ORDER BY score DESC,
--    user_id makes the order stable and lets top N use an Index Only Scan.
CREATE INDEX leaderboard_score_idx ON leaderboard (score DESC, user_id);

-- 3. Number of players with score >= s, for every score s.
--    Refreshed by the application every few seconds (REFRESH ... CONCURRENTLY).
CREATE MATERIALIZED VIEW score_rank AS
SELECT score,
       sum(count(*)) OVER (ORDER BY score DESC)::bigint AS ge_count
FROM leaderboard
GROUP BY score;

CREATE UNIQUE INDEX score_rank_score_idx ON score_rank (score);

-- 4. Rank = 1 + number of players with a higher score.
--    First a cheap lookup in score_rank (a few seconds old).
--    If fewer than 10 000 players are above, count them exactly by the index:
--    the top players always get a real-time rank.
--    ORDER BY ... LIMIT keeps the index plan: the function is planned without
--    knowing s, and a plain count(*) WHERE score > s got a full table scan.
CREATE OR REPLACE FUNCTION rank_of(s int) RETURNS bigint
LANGUAGE sql STABLE AS $$
  SELECT 1 + CASE
           WHEN approx.cnt >= 10000 THEN approx.cnt
           ELSE greatest(approx.cnt,
                         (SELECT count(*) FROM (SELECT 1 FROM leaderboard WHERE score > s
                                                ORDER BY score DESC LIMIT 10000) top))
         END
  FROM (SELECT coalesce((SELECT ge_count FROM score_rank
                         WHERE score > s ORDER BY score LIMIT 1), 0) AS cnt) approx
$$;

COMMIT;

VACUUM ANALYZE leaderboard;

\timing off
