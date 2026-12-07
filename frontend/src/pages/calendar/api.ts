import { http, ws } from '../../api/client';

export interface CalendarEvent {
  contentRefId: number;
  title: string | null;
  startAt: string;
  endAt: string;
  allDay: boolean;
  description: string | null;
  attendees: string[];
  deepLink: string | null;
  meetLink: string | null;
  meetingId: number | null;
  personal: boolean;
  /** 내 캘린더에 들어온 다른 워크스페이스의 팀 일정이면 그 워크스페이스 이름 (여기서는 수정·삭제할 수 없다) */
  otherWorkspaceName?: string | null;
}

export interface CalendarEventForm {
  title: string;
  startAt: string;
  endAt: string;
  participantIds: number[];
  description: string;
  /** true면 내 Google Calendar에만 등록 (새 일정만) */
  personal?: boolean;
}

export const getEvents = (workspaceId: string, from: string, to: string) =>
  http.get<CalendarEvent[]>(
    ws(workspaceId, `/calendar/events?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}`),
  );

export const createEvent = (workspaceId: string, body: CalendarEventForm) =>
  http.post<CalendarEvent>(ws(workspaceId, '/calendar/events'), body);

export const updateEvent = (workspaceId: string, id: number, body: Partial<CalendarEventForm>) =>
  http.patch<CalendarEvent>(ws(workspaceId, `/calendar/events/${id}`), body);

export const deleteEvent = (workspaceId: string, id: number) =>
  http.delete<void>(ws(workspaceId, `/calendar/events/${id}`));
