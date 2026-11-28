-- SIS #3, step 1: seed the leaderboard table.
--
-- Usage:
--   psql -v rows=1000000 -f sql/02_seed.sql     (default rows = 1000000)
--
-- user_id: gen_random_uuid()::text, 36 characters (built-in since PostgreSQL 13).
--
-- score: Pareto (power-law) distribution, inverse transform sampling:
--   U     ~ Uniform(0, 1]            -- 1 - random(), so U is never 0
--   score = floor(x_m / U^(1/alpha))
--   x_m   = 1                        -- minimum score
--   alpha = 1.2                      -- tail index: most players have low scores,
--                                    -- few players have very high scores
--   score = least(score, 1000000)    -- cap from above at 1 000 000
-- P(score > s) = (x_m / s)^alpha, so P(score > 1 000 000) = 1e6^-1.2 (about 1.6e-7):
-- the cap almost never triggers, it only guards against huge values.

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
