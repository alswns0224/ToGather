// P7 통합 검색 (참고, 설계서 수치 없음): 동시 20명 3분
import { login, me, get, think, stages, TREND_STATS } from './lib.js';

const QUERIES = ['회의', '발표 자료', '역할 분담', '초안', '드라이브', '요구사항', '보고서', '금요일 회의', '성능 시험', '회의록'];

export const options = {
  scenarios: {
    search: {
      executor: 'ramping-vus', startVUs: 0,
      stages: stages([{ duration: '30s', target: 20 }, { duration: '3m', target: 20 }]),
    },
  },
  thresholds: {
    'http_req_duration{name:search}': ['p(95)<3000'],
    http_req_failed: ['rate<0.01', { threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '30s' }],
  },
  summaryTrendStats: TREND_STATS,
};

export const setup = login;

export default function (data) {
  const q = QUERIES[Math.floor(Math.random() * QUERIES.length)];
  get(me(data), `/search?q=${encodeURIComponent(q)}&limit=20`, 'search');
  think();
}
