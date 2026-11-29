// P2 외부 콘텐츠 조회 - Google Drive (p2_external.js와 따로 잰다: Drive 연동을 나중에 연결함)
// 상한: 동시 2명, Drive 분당 30회 이하, 총 5분. 429가 나오면 즉시 멈춘다.
//   k6 run -e WS=<워크스페이스> -e FOLDERS=<폴더ID,폴더ID> p2_drive.js   (REAL_SESSION 환경 변수 필요)
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { BASE, TREND_STATS } from './lib.js';

const WS = __ENV.WS;
const FOLDERS = (__ENV.FOLDERS || '').split(',').filter(Boolean);
const SESSION = __ENV.REAL_SESSION;
const API = `${BASE}/api/workspaces/${WS}`;

// 한 반복 = Drive 2회 (파일 목록, 폴더 직접 조회). 분당 14회 반복 → 분당 28회 (+첫 호출 2회 = 30회)
export const options = {
  scenarios: {
    drive: { executor: 'constant-arrival-rate', rate: 14, timeUnit: '1m', duration: '5m', preAllocatedVUs: 2, maxVUs: 2 },
  },
  thresholds: {
    'http_req_duration{name:drive_files}': ['p(95)<5000'],
    'http_req_duration{name:drive_folder_files}': ['p(95)<5000'],
    http_req_failed: ['rate<0.01'],
  },
  summaryTrendStats: TREND_STATS,
};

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

const targets = () => [
  ['/drive/files', 'drive_files'],
  [`/drive/folders/${encodeURIComponent(FOLDERS[Math.floor(Math.random() * FOLDERS.length)])}/files`, 'drive_folder_files'],
];

export function setup() {
  if (!WS || !FOLDERS.length || !SESSION) throw new Error('WS, FOLDERS, REAL_SESSION이 필요하다');
  const first = {};
  for (const [path, name] of targets()) {
    const res = call(path, `first_${name}`);
    first[name] = { status: res.status, ms: Math.round(res.timings.duration) };
  }
  console.log(`P2 Drive 첫 호출: ${JSON.stringify(first)}`);
  return {};
}

export default function () {
  for (const [path, name] of targets()) call(path, name);
}
