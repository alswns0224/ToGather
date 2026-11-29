// P4 회의 시간 추천: 동시 50명, p95 ≤ 3초
// ONE_MEETING=1이면 모든 요청을 회의 1에 몰아 잠금 대기를 본다 (참고용 1회)
import { login, me, post, pick, think, stages, SCHEDULING_MEETINGS, TREND_STATS } from './lib.js';

export const options = {
  scenarios: {
    recommend: {
      executor: 'ramping-vus', startVUs: 0,
      stages: stages([{ duration: '1m', target: 50 }, { duration: '5m', target: 50 }]),
    },
  },
  thresholds: {
    'http_req_duration{name:recommend}': ['p(95)<3000'],
    http_req_failed: ['rate<0.01', { threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '30s' }],
  },
  summaryTrendStats: TREND_STATS,
};

export const setup = login;

export default function (data) {
  const meeting = __ENV.ONE_MEETING === '1' ? 1 : pick(SCHEDULING_MEETINGS);
  post(me(data), `/meetings/${meeting}/recommendations`, undefined, 'recommend');
  think();
}
