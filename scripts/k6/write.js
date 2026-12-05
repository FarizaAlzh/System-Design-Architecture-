// Write load: POST /v1/scores, default 5000 RPS.
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { BASE_URL, DURATION, intEnv, randomUser } from './common.js';

const RATE = intEnv('RATE', 5000);

// VUs = rate * response time: 500 VUs cover 5000 RPS up to 100 ms, 1500 up to 300 ms.
// If responses are slower, k6 reports dropped_iterations.
const PRE_VUS = intEnv('PRE_VUS', 500);
const MAX_VUS = intEnv('MAX_VUS', 1500);

const writeErrors = new Counter('write_errors');

export const options = {
    scenarios: {
        write: {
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

const PARAMS_BASE = { 'Content-Type': 'application/json' };

export default function () {
    const body = JSON.stringify({ user_id: randomUser(), points: 1 });
    const res = http.post(`${BASE_URL}/v1/scores`, body, {
        headers: { ...PARAMS_BASE, 'Idempotency-Key': crypto.randomUUID() },
        tags: { op: 'write' },
    });

    if (res.status !== 200 && res.status !== 202) {
        writeErrors.add(1, { status: String(res.status) });
    }
}
