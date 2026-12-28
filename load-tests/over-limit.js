import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const TARGET = __ENV.TARGET_URL || 'http://nginx:8080/api/v1/orders';
const API_KEY = __ENV.API_KEY;
const status200 = new Counter('status_200');
const status429 = new Counter('status_429');

if (!API_KEY) {
  throw new Error('API_KEY env var is required');
}

export const options = {
  scenarios: {
    over_limit: {
      executor: 'constant-arrival-rate',
      rate: 100,
      timeUnit: '1s',
      duration: '10s',
      preAllocatedVUs: 30,
      maxVUs: 100,
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const res = http.get(TARGET, { headers: { 'X-API-Key': API_KEY } });
  if (res.status === 200) status200.add(1);
  if (res.status === 429) status429.add(1);
  check(res, { 'status is 200 or 429': (r) => r.status === 200 || r.status === 429 });
}
