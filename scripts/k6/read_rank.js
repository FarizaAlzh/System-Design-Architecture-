// Read load: rank of one player, default 1000 RPS (half of the 2000 RPS reads).
// Groups: -e USERS=users_top.csv | users_mid.csv | users_tail.csv
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { BASE_URL, DURATION, USERS_FILE, intEnv, randomUser } from './common.js';

// users_top.csv -> "top", users.csv -> "random"
const GROUP = USERS_FILE.replace(/^users_?/, '').replace(/\.csv$/, '') || 'random';

const RATE = intEnv('RATE', 1000);
const PRE_VUS = intEnv('PRE_VUS', 200);
const MAX_VUS = intEnv('MAX_VUS', 1000);

// 404 means users.csv does not match the data in the database.
const rankErrors = new Counter('rank_errors');

export const options = {
    scenarios: {
        read_rank: {
            executor: 'constant-arrival-rate',
            rate: RATE,
            timeUnit: __ENV.TIME_UNIT || '1s',
            duration: DURATION,
            preAllocatedVUs: PRE_VUS,
            maxVUs: MAX_VUS,
        },
    },
    summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)'],
};

export default function () {
    const res = http.get(`${BASE_URL}/v1/scores/${randomUser()}`, { tags: { op: 'rank', group: GROUP } });

    if (res.status !== 200) {
        rankErrors.add(1, { status: String(res.status) });
    }
}
