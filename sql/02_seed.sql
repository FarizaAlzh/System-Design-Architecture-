-- Seed data.
-- Usage: psql -v rows=1000000 -f sql/02_seed.sql   (default 1 000 000 rows)
--
-- Scores follow a Pareto distribution (x_m = 1, alpha = 1.2):
-- most players have low scores, a few have very high ones.
-- score = floor(1 / U^(1/alpha)), U = 1 - random() so U is never 0, capped at 1 000 000.

\if :{?rows}
\else
  \set rows 1000000
\endif

\timing on

INSERT INTO leaderboard (user_id, score)
SELECT gen_random_uuid()::text,
       least(floor(1.0 / power(1.0 - random(), 1.0 / 1.2)), 1000000)::int
FROM generate_series(1, :rows);

ANALYZE leaderboard;

\timing off
