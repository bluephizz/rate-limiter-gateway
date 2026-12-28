import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const TARGET = __ENV.TARGET_URL || 'http://nginx:8080/api/v1/orders';
const API_KEY = __ENV.API_KEY;
const status200 = new Counter('status_200');
const statusDegraded = new Counter('status_degraded');
const status429 = new Counter('status_429');
const status503 = new Counter('status_503');

if (!API_KEY) {
  throw new Error('API_KEY env var is required');
}

export const options = {
  scenarios: {
    chaos: {
      executor: 'constant-arrival-rate',
      rate: 50,
      timeUnit: '1s',
      duration: '20s',
      preAllocatedVUs: 25,
      maxVUs: 100,
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const res = http.get(TARGET, { headers: { 'X-API-Key': API_KEY } });
  if (res.status === 200) {
    status200.add(1);
    if (res.headers['X-Ratelimit-Status'] === 'degraded' || res.headers['X-RateLimit-Status'] === 'degraded') {
      statusDegraded.add(1);
    }
  } else if (res.status === 429) {
    status429.add(1);
  } else if (res.status === 503) {
    status503.add(1);
  }
  check(res, { 'expected status': (r) => r.status === 200 || r.status === 429 || r.status === 503 });
}
