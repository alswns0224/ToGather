// P2 외부 서비스 콘텐츠 조회 5초 이내 (실제 Slack·Notion·Google Calendar API 호출 포함)
// 개발 DB 서버 + 사람이 준 로그인 세션(REAL_SESSION 환경 변수, 파일에 적지 않는다)으로 잰다.
// 상한: 동시 2명, 서비스당 분당 30회 이하, 총 5분. 429가 나오면 즉시 멈춘다.
//   k6 run -e WS=<워크스페이스> -e CHANNEL=<Slack 채널> -e PAGES=<콘텐츠ID,콘텐츠ID> p2_external.js
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { BASE, TREND_STATS } from './lib.js';

const WS = __ENV.WS;
const CHANNEL = __ENV.CHANNEL;
const PAGES = (__ENV.PAGES || '').split(',').filter(Boolean);
const SESSION = __ENV.REAL_SESSION;
const API = `${BASE}/api/workspaces/${WS}`;

// 한 반복 = Slack 2회, Notion 3회, Calendar 1회. 분당 9회 반복 → Notion 분당 27회(+첫 호출 3회 = 30회), Slack 18회, Calendar 9회
export const options = {
  scenarios: {
    external: { executor: 'constant-arrival-rate', rate: 9, timeUnit: '1m', duration: '5m', preAllocatedVUs: 2, maxVUs: 2 },
  },
  thresholds: {
    'http_req_duration{name:slack_channels}': ['p(95)<5000'],
    'http_req_duration{name:slack_messages}': ['p(95)<5000'],
    'http_req_duration{name:notion_pages}': ['p(95)<5000'],
    'http_req_duration{name:notion_page}': ['p(95)<5000'],
    'http_req_duration{name:notion_blocks}': ['p(95)<5000'],
    'http_req_duration{name:calendar_events}': ['p(95)<5000'],
    http_req_failed: ['rate<0.01'],
  },
  summaryTrendStats: TREND_STATS,
};

function month() {
  const now = new Date(Date.now() + 9 * 3600000); // 한국 시간
  const y = now.getUTCFullYear();
  const m = now.getUTCMonth();
  const pad = (n) => String(n).padStart(2, '0');
  const first = `${y}-${pad(m + 1)}-01T00:00:00`;
  const next = new Date(Date.UTC(y, m + 1, 1));
  return { from: first, to: `${next.getUTCFullYear()}-${pad(next.getUTCMonth() + 1)}-01T00:00:00` };
}

function call(path, name) {
  const res = http.get(`${API}${path}`, {
    headers: { Cookie: `JSESSIONID=${SESSION}` },
    tags: { name },
    responseCallback: http.expectedStatuses(200),
    timeout: '30s',
  });
  check(res, { [`${name} 200`]: (r) => r.status === 200 });
  if (res.status === 429) {
    console.error(`429 요청 한도: ${name} → 즉시 중단`);
    exec.test.abort('429');
  }
  return res;
}

const TARGETS = () => {
  const { from, to } = month();
  const page = PAGES[Math.floor(Math.random() * PAGES.length)];
  return [
    ['/slack/channels', 'slack_channels'],
    [`/slack/channels/${encodeURIComponent(CHANNEL)}/messages?page=0&size=30`, 'slack_messages'],
    ['/notion/pages', 'notion_pages'],
    [`/notion/pages/${page}`, 'notion_page'],
    [`/notion/pages/${page}/blocks`, 'notion_blocks'],
    [`/calendar/events?from=${from}&to=${to}`, 'calendar_events'],
  ];
};

// 처음 1회는 따로 기록한다 (서버 캐시가 비어 있을 때의 시간)
export function setup() {
  if (!WS || !CHANNEL || !PAGES.length || !SESSION) throw new Error('WS, CHANNEL, PAGES, REAL_SESSION이 필요하다');
  const first = {};
  for (const [path, name] of TARGETS()) {
    const res = call(path, `first_${name}`);
    first[name] = { status: res.status, ms: Math.round(res.timings.duration) };
  }
  console.log(`P2 첫 호출: ${JSON.stringify(first)}`);
  return {};
}

export default function () {
  for (const [path, name] of TARGETS()) call(path, name);
}
