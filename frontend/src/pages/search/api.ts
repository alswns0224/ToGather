import { http, ws } from '../../api/client';
import type { Provider } from '../integration/api';
import type { TaskSummary } from '../task/api';

/** 통합 검색 대상 서비스 */
export type SearchProvider = Extract<Provider, 'SLACK' | 'NOTION' | 'GOOGLE_DRIVE'>;

export interface SearchItem {
  contentRefId: number;
  provider: SearchProvider;
  title: string | null;
  snippet: string;
  deepLink: string | null;
  createdAt: string | null;
  authorName: string | null;
  /** 관련도 (0~1) */
  score: number;
  /** /workspaces/{id} 뒤에 붙여 ToGather 안에서 여는 경로 */
  appPath: string;
  tasks: TaskSummary[];
}

export interface SearchResponse {
  query: string;
  items: SearchItem[];
  /** 아직 검색에 반영되지 않은 콘텐츠 수 */
  pending: number;
  /** 검색어에 날짜 표현("12월 초", "다음 주")이 있으면 그 기간의 일정 */
  schedule?: SearchSchedule | null;
}

export interface SearchScheduleEvent {
  contentRefId: number | null;
  title: string | null;
  startAt: string | null;
  endAt: string | null;
  allDay: boolean;
  /** 내 개인 캘린더 일정 (아니면 팀 일정) */
  personal: boolean;
  meetingId: number | null;
}

export interface SearchSchedule {
  /** 예: "12월 초 (12/1~12/10)" */
  label: string;
  from: string;
  to: string;
  events: SearchScheduleEvent[];
  /** 일정을 읽지 못했을 때 안내 (캘린더 미연동 등) */
  notice: string | null;
}

/** 검색 결과 상위 자료로 AI가 만든 짧은 답 */
export interface SearchAnswerResponse {
  query: string;
  /** 자료로 답할 수 있었는지 */
  found: boolean;
  answer: string;
  /** 답의 근거가 된 검색 결과 */
  sources: SearchItem[];
}

/** "AI 답변 보기"를 눌렀을 때만 부른다 (검색할 때마다 Gemini를 부르지 않도록) */
export const askSearchAnswer = (workspaceId: string, q: string, providers: SearchProvider[]) =>
  http.post<SearchAnswerResponse>(ws(workspaceId, '/search/answer'), {
    q,
    providers: providers.length > 0 ? providers : null,
  });

export const search = (workspaceId: string, q: string, providers: SearchProvider[]) => {
  const params = new URLSearchParams({ q });
  if (providers.length > 0) params.set('providers', providers.join(','));
  return http.get<SearchResponse>(ws(workspaceId, `/search?${params}`));
};
