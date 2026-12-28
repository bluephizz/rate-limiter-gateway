import http from 'k6/http';
import { check } from 'k6';

const TARGET = __ENV.TARGET_URL || 'http://nginx:8080/api/v1/orders';
const API_KEY = __ENV.API_KEY;
const RATE = parseInt(__ENV.RATE || '200', 10);
const DURATION = __ENV.DURATION || '15s';

if (!API_KEY) {
  throw new Error('API_KEY env var is required');
}

export const options = {
  scenarios: {
    through_gateway: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 50,
      maxVUs: 200,
    },
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const res = http.get(TARGET, { headers: { 'X-API-Key': API_KEY } });
  check(res, { 'status is 200': (r) => r.status === 200 });
}
