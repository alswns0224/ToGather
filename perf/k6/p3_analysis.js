// P3 Slack 논의 분석 30초 이내 (Gemini 실제 호출). 상한: 분석 요청 총 15회 (Gemini 20회 이하)
// 아직 분석하지 않은 시드 스레드 51~65만 쓴다 (같은 스레드를 다시 분석하면 새 메시지가 없어 바로 끝나므로).
//   MODE=seq  : 스레드 51~60을 하나씩 10회
//   MODE=conc : 스레드 61~65를 동시에 5개 1회
import http from 'k6/http';
import { check } from 'k6';
import { login, API, TREND_STATS } from './lib.js';

const MODE = __ENV.MODE || 'seq';
const root = (thread) => (thread - 1) * 20 + 1; // seed.sql: 스레드 t의 루트 content_ref_id

export const options = {
  scenarios: MODE === 'seq'
    ? { analysis: { executor: 'per-vu-iterations', vus: 1, iterations: 10, maxDuration: '30m' } }
    : { analysis: { executor: 'per-vu-iterations', vus: 5, iterations: 1, maxDuration: '10m' } },
  thresholds: { 'http_req_duration{name:analysis}': ['p(95)<30000'] },
  summaryTrendStats: TREND_STATS,
};

export const setup = login;

export default function (data) {
  const thread = MODE === 'seq' ? 51 + __ITER : 60 + __VU;
  const user = data.sessions[(thread - 1) % data.sessions.length];
  const res = http.post(`${API}/analyses`, JSON.stringify({ contentRefId: root(thread) }), {
    headers: { Cookie: `JSESSIONID=${user.sid}`, 'Content-Type': 'application/json' },
    tags: { name: 'analysis' },
    timeout: '180s',
  });
  let status = `HTTP ${res.status}`;
  try {
    status = res.status === 200 ? res.json('data.status') : `${res.status} ${res.json('code') || ''}`;
  } catch (e) { /* 본문이 JSON이 아니면 상태 코드만 */ }
  check(res, { 'analysis 200': (r) => r.status === 200, 'analysis 30s 이내': (r) => r.timings.duration <= 30000 });
  console.log(`P3 thread=${thread} ms=${Math.round(res.timings.duration)} result=${status}`);
  if (res.status === 429) throw new Error('429 요청 한도: 즉시 중단');
}
