// P5 Task 협업 맥락 조회: 동시 50명, p95 ≤ 5초
import { login, me, get, pick, think, stages, TASKS, TREND_STATS } from './lib.js';

export const options = {
  scenarios: {
    context: {
      executor: 'ramping-vus', startVUs: 0,
      stages: stages([{ duration: '1m', target: 50 }, { duration: '5m', target: 50 }]),
    },
  },
  thresholds: {
    'http_req_duration{name:context}': ['p(95)<5000'],
    http_req_failed: ['rate<0.01', { threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '30s' }],
  },
  summaryTrendStats: TREND_STATS,
};

export const setup = login;

export default function (data) {
  get(me(data), `/tasks/${pick(TASKS)}/context`, 'context');
  think();
}
