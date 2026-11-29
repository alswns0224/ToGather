// P6 혼합 시나리오: 동시 50명, 오류율 1% 미만 (실제 화면 흐름을 흉내 낸다)
import { group } from 'k6';
import {
  login, me, get, post, patch, pick, think, stages, meetingsOf,
  TASKS, MEETINGS, ANALYSES, SCHEDULING_MEETINGS, TREND_STATS,
} from './lib.js';

const READS = ['dashboard_workspace', 'dashboard_members', 'dashboard_tasks', 'dashboard_progress', 'dashboard_due_tasks',
  'dashboard_drive', 'dashboard_notion', 'dashboard_slack', 'dashboard_analyses', 'dashboard_meetings',
  'dashboard_suggestions', 'dashboard_integrations', 'dashboard_todos', 'task_list', 'task_detail', 'meeting_detail',
  'availability_me', 'availability_save', 'analysis_detail', 'task_create', 'task_update'];

const thresholds = {
  http_req_failed: ['rate<0.01', { threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '30s' }],
  'http_req_duration{name:context}': ['p(95)<5000'],
  'http_req_duration{name:recommend}': ['p(95)<3000'],
};
READS.forEach((n) => { thresholds[`http_req_duration{name:${n}}`] = ['p(95)<2000']; });

export const options = {
  scenarios: {
    mixed: {
      executor: 'ramping-vus', startVUs: 0,
      stages: stages([{ duration: '2m', target: 50 }, { duration: '10m', target: 50 }, { duration: '1m', target: 0 }]),
    },
  },
  thresholds,
  summaryTrendStats: TREND_STATS,
};

export const setup = login;

export default function (data) {
  const u = me(data);

  group('1 대시보드', () => {
    // HomePage.tsx가 한 번에 부르는 API (perf 워크스페이스는 연동이 없어 외부 API를 부르지 않는다)
    get(u, '', 'dashboard_workspace');
    get(u, '/members', 'dashboard_members');
    get(u, '/tasks?page=0&size=5', 'dashboard_tasks');
    get(u, '/tasks/progress', 'dashboard_progress');
    get(u, '/tasks?status=IN_PROGRESS&sort=DUE_DATE&page=0&size=5', 'dashboard_due_tasks');
    get(u, '/drive/files', 'dashboard_drive');
    get(u, '/notion/pages', 'dashboard_notion');
    get(u, '/slack/channels', 'dashboard_slack');
    get(u, '/analyses', 'dashboard_analyses');
    get(u, '/meetings', 'dashboard_meetings');
    get(u, '/assistant/suggestions', 'dashboard_suggestions');
    get(u, '/integrations', 'dashboard_integrations');
    get(u, '/assistant/todos', 'dashboard_todos');
  });
  think();

  group('2 팀 작업', () => {
    get(u, '/tasks?page=0&size=20', 'task_list');
    think();
    const taskId = pick(TASKS);
    get(u, `/tasks/${taskId}`, 'task_detail');
    get(u, `/tasks/${taskId}/context`, 'context');
  });
  think();

  group('3 회의', () => {
    const mine = meetingsOf(u.userId);
    const scheduling = mine.length ? mine[pick(mine.length) - 1] : pick(SCHEDULING_MEETINGS);
    const meetingId = Math.random() < 0.3 ? pick(MEETINGS) : scheduling;
    const detail = get(u, `/meetings/${meetingId}`, 'meeting_detail');
    if (meetingId > SCHEDULING_MEETINGS) return; // 확정된 회의는 상세만 본다
    // 화면(MeetingDetailPage)도 참여자일 때만 내 가용 시간 표를 불러온다
    const participating = mine.indexOf(meetingId) >= 0;
    if (participating) get(u, `/meetings/${meetingId}/availability/me`, 'availability_me');
    think();
    if (participating && Math.random() < 0.1) {
      // 후보 시작 시각(서버 현지 시각 문자열)을 기준으로 30분 칸 24개를 고른다
      const start = new Date(`${detail.json('data.candidateStartAt')}Z`);
      const slots = {};
      const offset = pick(10) - 1;
      for (let d = 0; d < 3; d++) {
        for (let c = 0; c < 8; c++) {
          const t = new Date(start.getTime() + d * 86400000 + (offset + c) * 1800000);
          const key = t.toISOString().slice(0, 19);
          slots[key] = { startAt: key, preference: c % 4 === 0 ? 'NOT_PREFERRED' : 'AVAILABLE' };
        }
      }
      post(u, `/meetings/${meetingId}/availability/me`, { slots: Object.values(slots) }, 'availability_save');
    }
    post(u, `/meetings/${meetingId}/recommendations`, undefined, 'recommend');
  });
  think();

  group('4 논의 분석', () => {
    get(u, `/analyses/${pick(ANALYSES)}`, 'analysis_detail');
  });
  think();

  if (Math.random() < 0.05) {
    group('5 작업 쓰기', () => {
      const created = post(u, '/tasks', {
        title: `k6 작업 ${__VU}-${__ITER}`, description: '부하 시험으로 만든 작업', assigneeId: u.userId,
        dueDate: '2026-12-20', dueTime: '18:00',
      }, 'task_create');
      const id = created.status < 300 ? created.json('data.taskId') : null;
      if (id) {
        think();
        patch(u, `/tasks/${id}`, {
          title: `k6 작업 ${__VU}-${__ITER} 수정`, description: '수정함', assigneeId: u.userId,
          dueDate: '2026-12-21', dueTime: '10:00',
        }, 'task_update');
      }
    });
    think();
  }
}
