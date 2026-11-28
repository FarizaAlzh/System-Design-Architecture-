// SIS #3: shared code for the k6 scripts (decisions D9: REST only, D11: read split).
import { SharedArray } from 'k6/data';

// Base URL of the REST API (port 8080). Override: k6 run -e BASE_URL=http://host:8080 ...
export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

// Test duration. Override with -e DURATION=30s for a dry run.
// Do NOT use the CLI flag --duration: with scenarios in options, k6 replaces them with a
// default constant-VUs scenario, and the run is no longer constant-arrival-rate.
export const DURATION = __ENV.DURATION || '3m';

// user_id list: one id per line, no header. Exported from the DB by scripts/k6/export_users.sh.
// File name from -e USERS=... (default users.csv), relative to this folder:
//   users.csv (100 000 random), users_top.csv, users_mid.csv, users_tail.csv (rank groups, D16).
// SharedArray keeps one read-only copy for all VUs instead of one copy per VU.
// open() resolves the path relative to this file.
export const USERS_FILE = __ENV.USERS || 'users.csv';

export const USERS = new SharedArray('users', function () {
    return open(`./${USERS_FILE}`)
        .split('\n')
        .map((line) => line.trim())
        .filter((line) => line.length > 0);
});

export function randomUser() {
    return USERS[Math.floor(Math.random() * USERS.length)];
}

// Reads an integer from the environment, with a default.
export function intEnv(name, defaultValue) {
    const value = __ENV[name];
    return value === undefined || value === '' ? defaultValue : parseInt(value, 10);
}
