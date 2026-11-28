// SIS #3: write load, POST /v1/scores at a constant arrival rate (default 5000 RPS, SIS #1).
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { BASE_URL, DURATION, intEnv, randomUser } from './common.js';

const RATE = intEnv('RATE', 5000); // step 10 uses -e RATE=15000

// VU sizing (Little's law): VUs needed = rate * response time.
//   preAllocatedVUs 500  -> enough for 5000 RPS while responses take <= 100 ms.
//   maxVUs 1500          -> enough for 5000 RPS while responses take <= 300 ms.
// When the system answers slower than that, k6 runs out of VUs and counts dropped_iterations:
// the target rate is not reached, and that IS the result to record (not a k6 problem).
// The cap is deliberate: k6 runs on the same Mac as the app (D10), and thousands of extra VUs
// would take CPU and memory from the app and distort the measurement.
// Override: -e PRE_VUS=... -e MAX_VUS=...
const PRE_VUS = intEnv('PRE_VUS', 500);
const MAX_VUS = intEnv('MAX_VUS', 1500);

// Failed responses (status != 200), tagged by status code.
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
    summaryTrendStats: ['avg', 'p(95)', 'p(99)'],
    // No thresholds on purpose: the run only measures.
};

const PARAMS_BASE = { 'Content-Type': 'application/json' };

export default function () {
    const body = JSON.stringify({ user_id: randomUser(), points: 1 });
    const res = http.post(`${BASE_URL}/v1/scores`, body, {
        headers: { ...PARAMS_BASE, 'Idempotency-Key': crypto.randomUUID() },
        tags: { op: 'write' },
    });

    if (res.status !== 200) {
        writeErrors.add(1, { status: String(res.status) });
    }
}
