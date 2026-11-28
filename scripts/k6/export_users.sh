#!/usr/bin/env bash
# SIS #3: export user_id lists for k6 from the database (decisions D11, D16).
# Run from anywhere: scripts/k6/export_users.sh
# The database must hold the dataset the runs use (restore the dump first).
#
#   users.csv       100 000 random players         (write.js, read_rank.js default)
#   users_top.csv   first 1000 by score            (rank, group "top", D16)
#   users_mid.csv   1000 around the middle of the players with score > 1 (rank, group "mid", D16)
#   users_tail.csv  1000 random players with score = 1 (rank, group "tail", D16)
#
# Every query excludes the smoke-check player from step 1, part C
# (it is not in the dump, so it would return 404 after pg_restore).
set -euo pipefail

cd "$(dirname "$0")/../.."
OUT=scripts/k6
EXCLUDE="user_id <> '6136007e-f022-4ad0-836a-a725877b69cf'"

export_csv() {
    local file=$1 query=$2
    docker compose exec -T postgres psql -U lb -d leaderboard -v ON_ERROR_STOP=1 \
        -c "\copy (${query}) TO STDOUT CSV" > "${OUT}/${file}"
}

export_csv users.csv \
    "SELECT user_id FROM leaderboard WHERE ${EXCLUDE} ORDER BY random() LIMIT 100000"

export_csv users_top.csv \
    "SELECT user_id FROM leaderboard WHERE ${EXCLUDE} ORDER BY score DESC, user_id LIMIT 1000"

# D16, group "mid": the median score is 1, so the plain median would coincide with "tail".
# Instead: the middle of the set score > 1. Positions n/2-499 .. n/2+500 in the order score DESC,
# where n = number of players with score > 1 (on the 1M dataset: about 217 500 .. 218 500).
# Players with score > 1 are exactly the top n of the whole table, so this is also the global position.
# Note: with ties, the competition rank (1 + number of players with a higher score) is the same for
# all players of one score. On the 1M dataset all 1000 have score = 3 and rank 189 749 (no player has a
# rank inside 217 500 .. 218 500: ranks jump from 189 749 (score 3) to 268 085 (score 2)).
export_csv users_mid.csv \
    "SELECT user_id FROM (SELECT user_id, row_number() OVER (ORDER BY score DESC, user_id) AS rn, count(*) OVER () AS n FROM leaderboard WHERE ${EXCLUDE} AND score > 1) r WHERE rn > n / 2 - 500 AND rn <= n / 2 + 500"

export_csv users_tail.csv \
    "SELECT user_id FROM leaderboard WHERE ${EXCLUDE} AND score = 1 ORDER BY random() LIMIT 1000"

wc -l "${OUT}"/users*.csv
