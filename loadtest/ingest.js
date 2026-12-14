// k6 ingest load test for hookrelay (E7). Run with `make loadtest`.
// Env: BASE_URL (default http://localhost:8080), API_KEY (default: the dev key),
//      SINK_URL (webhook target as seen by the app), RATE (events/s), DURATION, ENDPOINTS,
//      DRAIN_TIMEOUT (seconds teardown waits for queued deliveries before deleting endpoints).
import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE_URL = (__ENV.BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
// DEV ONLY default, same as the compose default.
const API_KEY = __ENV.API_KEY || 'dev-only-api-key-change-me-0123456789';
const SINK_URL = __ENV.SINK_URL || 'http://webhook-sink:8080/hooks';
const RATE = parseInt(__ENV.RATE || '50', 10);
const DURATION = __ENV.DURATION || '60s';
const ENDPOINTS = parseInt(__ENV.ENDPOINTS || '5', 10);
// Seconds teardown waits for the endpoints' PENDING/FAILED deliveries to drain before deleting them.
const DRAIN_TIMEOUT = parseInt(__ENV.DRAIN_TIMEOUT || '120', 10);

const params = {
  headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${API_KEY}` },
};

export const options = {
  scenarios: {
    ingest: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: Math.max(10, Math.ceil(RATE / 5)),
      maxVUs: Math.max(50, RATE * 2),
    },
  },
  teardownTimeout: `${DRAIN_TIMEOUT + 60}s`,
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<300'],
  },
};

export function setup() {
  const ids = [];
  for (let i = 0; i < ENDPOINTS; i++) {
    const res = http.post(
      `${BASE_URL}/api/v1/endpoints`,
      JSON.stringify({ url: SINK_URL, description: `loadtest ${i}`, eventTypes: ['load.test'] }),
      params,
    );
    if (res.status !== 201) {
      throw new Error(`could not create endpoint ${i}: HTTP ${res.status} ${res.body}`);
    }
    ids.push(res.json('id'));
  }
  return { ids };
}

export default function () {
  const body = JSON.stringify({
    eventType: 'load.test',
    payload: { n: Math.floor(Math.random() * 1e9), s: Math.random().toString(36).slice(2, 12), ts: Date.now() },
  });
  const res = http.post(`${BASE_URL}/api/v1/events`, body, params);
  check(res, { 'accepted (202)': (r) => r.status === 202 });
}

function inFlight(id) {
  let total = 0;
  for (const status of ['PENDING', 'FAILED']) {
    const res = http.get(
      `${BASE_URL}/api/v1/deliveries?endpointId=${id}&status=${status}&size=1`,
      params,
    );
    total += res.status === 200 ? res.json('totalElements') : 1;
  }
  return total;
}

export function teardown(data) {
  // Deleting an endpoint makes its queued deliveries DEAD ("Endpoint deleted"), which would skew
  // the results: wait until every endpoint has drained (or DRAIN_TIMEOUT elapses) first.
  const deadline = Date.now() + DRAIN_TIMEOUT * 1000;
  let remaining = data.ids.reduce((sum, id) => sum + inFlight(id), 0);
  while (remaining > 0 && Date.now() < deadline) {
    sleep(2);
    remaining = data.ids.reduce((sum, id) => sum + inFlight(id), 0);
  }
  if (remaining > 0) {
    console.warn(`teardown: ${remaining} deliveries still in flight after ${DRAIN_TIMEOUT}s`);
  }
  for (const id of data.ids) {
    http.del(`${BASE_URL}/api/v1/endpoints/${id}`, null, params);
  }
}
