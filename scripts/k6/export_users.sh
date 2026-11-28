#!/usr/bin/env bash
# Exports user_id lists for k6 from the database.
#   users.csv       100 000 random players
#   users_top.csv   top 1000 by score
#   users_mid.csv   1000 players from the middle of the players with score > 1
#   users_tail.csv  1000 random players with score = 1
# The smoke-test user is excluded: it is not in the dump.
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

# The median score is 1, so the plain median would be the same as "tail".
# On the 1M dataset all these players have score = 3.
export_csv users_mid.csv \
    "SELECT user_id FROM (SELECT user_id, row_number() OVER (ORDER BY score DESC, user_id) AS rn, count(*) OVER () AS n FROM leaderboard WHERE ${EXCLUDE} AND score > 1) r WHERE rn > n / 2 - 500 AND rn <= n / 2 + 500"

export_csv users_tail.csv \
    "SELECT user_id FROM leaderboard WHERE ${EXCLUDE} AND score = 1 ORDER BY random() LIMIT 1000"

wc -l "${OUT}"/users*.csv
