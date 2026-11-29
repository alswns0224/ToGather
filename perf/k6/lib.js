// 공통: 시험용 로그인(perf 프로필 전용 API), 요청 헬퍼, 시드 ID 정보
import http from 'k6/http';
import { check, sleep } from 'k6';

export const BASE = __ENV.BASE || 'http://localhost:8080';
export const WS = __ENV.WS || '1';
export const API = `${BASE}/api/workspaces/${WS}`;

// seed.sql과 맞춘 값
export const USERS = 50;
export const TASKS = 300;
export const SCHEDULING_MEETINGS = 20; // 1~20
export const MEETINGS = 30;
export const ANALYSES = 50;

/** seed.sql: 회의 m의 참여자 = ((m-1) + i*5) % 50 + 1 (i = 0..9) */
export function meetingsOf(userId) {
  const list = [];
  for (let m = 1; m <= SCHEDULING_MEETINGS; m++) {
    for (let i = 0; i < 10; i++) {
      if (((m - 1) + i * 5) % 50 + 1 === userId) list.push(m);
    }
  }
  return list;
}

/** perf-01 ~ perf-50 세션을 받는다. 가상 사용자 __VU마다 다른 사용자를 쓴다. */
export function login() {
  const sessions = [];
  for (let u = 1; u <= USERS; u++) {
    // 앞 사용자의 쿠키를 보내면 서버가 그 세션을 지우고 새로 만든다 (세션 고정 방지) → 매번 비운다
    http.cookieJar().clear(BASE);
    const res = http.post(`${BASE}/api/perf/session`, JSON.stringify({ userId: u }), {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: 'perf_login' },
    });
    if (res.status !== 200) throw new Error(`perf 로그인 실패: user=${u} status=${res.status}`);
    sessions.push({ userId: u, sid: res.json('sessionId') });
  }
  http.cookieJar().clear(BASE);
  return { sessions };
}

export function me(data) {
  return data.sessions[(__VU - 1) % data.sessions.length];
}

function params(user, name) {
  return {
    headers: { Cookie: `JSESSIONID=${user.sid}`, 'Content-Type': 'application/json' },
    tags: { name },
    responseCallback: http.expectedStatuses(200, 201, 204),
  };
}

function ok(res, name) {
  check(res, {
    [`${name} 2xx`]: (r) => r.status >= 200 && r.status < 300,
    [`${name} {data}`]: (r) => r.status === 204 || (typeof r.body === 'string' && r.body.indexOf('"data"') >= 0),
  });
  return res;
}

export const get = (user, path, name) => ok(http.get(`${API}${path}`, params(user, name)), name);
export const post = (user, path, body, name) =>
  ok(http.post(`${API}${path}`, body === undefined ? null : JSON.stringify(body), params(user, name)), name);
export const patch = (user, path, body, name) =>
  ok(http.patch(`${API}${path}`, JSON.stringify(body), params(user, name)), name);

export const pick = (n) => Math.floor(Math.random() * n) + 1;
export const think = () => sleep(1 + Math.random() * 2);

/** WARMUP=1이면 10명 1분 예열(결과는 버린다), 아니면 주어진 단계 */
export function stages(main) {
  return __ENV.WARMUP === '1' ? [{ duration: '1m', target: 10 }] : main;
}

export const TREND_STATS = ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max', 'count'];
