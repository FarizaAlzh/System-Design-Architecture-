// Read load: top 10, default 1000 RPS (half of the 2000 RPS reads).
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { BASE_URL, DURATION, intEnv } from './common.js';

const RATE = intEnv('RATE', 1000);
const PRE_VUS = intEnv('PRE_VUS', 200);
const MAX_VUS = intEnv('MAX_VUS', 1000);

const topErrors = new Counter('top_errors');

export const options = {
    scenarios: {
        read_top: {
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
    const res = http.get(`${BASE_URL}/v1/scores?limit=10`, { tags: { op: 'top' } });

    if (res.status !== 200) {
        topErrors.add(1, { status: String(res.status) });
    }
}
