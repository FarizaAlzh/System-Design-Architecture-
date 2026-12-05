// Ramp the write load to see HPA: 5000 -> 8000 -> 5000 RPS.
import http from 'k6/http';
import { Counter } from 'k6/metrics';
import { BASE_URL, randomUser } from './common.js';

const writeErrors = new Counter('write_errors');

export const options = {
    scenarios: {
        ramp: {
            executor: 'ramping-arrival-rate',
            startRate: 500,
            timeUnit: '1s',
            preAllocatedVUs: 500,
            maxVUs: 2000,
            stages: [
                { target: 5000, duration: '1m' },
                { target: 8000, duration: '2m' },
                { target: 5000, duration: '1m' },
            ],
        },
    },
    summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)'],
};

export default function () {
    const body = JSON.stringify({ user_id: randomUser(), points: 1 });
    const res = http.post(`${BASE_URL}/v1/scores`, body, {
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': crypto.randomUUID() },
        tags: { op: 'write' },
    });
    if (res.status !== 200 && res.status !== 202) {
        writeErrors.add(1, { status: String(res.status) });
    }
}
