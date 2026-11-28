import { SharedArray } from 'k6/data';

export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

// Use -e DURATION=30s, not --duration: the CLI flag replaces the scenarios below.
export const DURATION = __ENV.DURATION || '3m';

// One user_id per line, no header. Created by export_users.sh.
// Files: users.csv, users_top.csv, users_mid.csv, users_tail.csv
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

export function intEnv(name, defaultValue) {
    const value = __ENV[name];
    return value === undefined || value === '' ? defaultValue : parseInt(value, 10);
}
