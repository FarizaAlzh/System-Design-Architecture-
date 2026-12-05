-- Fix for rank_of(): the exact count for top players used a full table scan.
-- The function is planned without knowing s, so "score > s" looked like a third
-- of the table. ORDER BY score DESC LIMIT 10000 makes the index plan the cheapest one.
-- Usage: psql -f sql/04_fix_rank_of.sql   (no restart needed)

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
