import DateTimePicker, {DatePicker} from '../../components/DateTimePicker';
// UI-13 AI 업무 보조 (담당: B)
import { useEffect, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router';
import {
  approveSchedule,
  approveTeamTask,
  approveTeamSchedule,
  dismissSuggestion,
  getSuggestions,
  updateSuggestion,
  candidateWhen,
  isDateOnly,
  type SuggestionDTO,
} from './api';
import { ApiError } from '../../api/client';
import { getMembers, type MemberResponse } from '../workspace/api';
import { useLoginUser } from '../../components/RequireAuth';
import { useAsync } from '../../hooks/useAsync';
import { useWorkspaceEvents } from '../../hooks/useWorkspaceEvents';
import { ErrorBox, Loading } from '../../components/Status';
import PageHeader from '../../components/PageHeader';
import ServiceLogo from '../../components/ServiceLogo';
import NavIcon from '../../layouts/NavIcon';
import { formatDate, formatDateTime, formatDue, timeInput } from '../../utils/date';
import DueTimeInput from '../../components/DueTimeInput';
import { useDetection } from './detectionStore';
import './assistant.css';

type Tab = 'SCHEDULE' | 'TASK';

export default function AssistantPage() {
  const { workspaceId = '' } = useParams();
  return <AssistantContent key={workspaceId} workspaceId={workspaceId} />;
}

function AssistantContent({ workspaceId }: { workspaceId: string }) {
  const [tab, setTab] = useState<Tab>('SCHEDULE');
  const suggestions = useAsync(() => getSuggestions(workspaceId), [workspaceId]);
  const members = useAsync(() => getMembers(workspaceId), [workspaceId]);
  const [approved, setApproved] = useState<{ text: string; to: string } | null>(null);
  // 찾는 중 상태는 화면 밖에 둔다. 다른 메뉴로 갔다 와도 "살펴보는 중"과 결과가 이어서 보인다.
  const detection = useDetection(workspaceId);
  const detecting = detection.running;
  const outcome = detection.outcome;
  const sourceWarnings = outcome?.ok ? outcome.result.warnings ?? [] : [];
  const notice = !outcome
    ? null
    : outcome.ok
      ? {
          ok: true,
          text:
            outcome.result.scannedMessages === 0
              ? '새로 살펴볼 메시지가 없습니다.'
              : `메시지 ${outcome.result.scannedMessages}개를 살펴보고 후보 ${outcome.result.created.length}개를 찾았습니다.`,
        }
      : { ok: false, text: `후보를 찾지 못했습니다. ${outcome.message}` };

  const reload = () => {
    suggestions.reload();
  };

  // 다른 팀원이 같은 후보를 팀 작업·팀 일정으로 등록하면 서버가 내 후보를 내리고 알려 준다. 바로 다시 불러온다.
  useWorkspaceEvents(workspaceId, (event) => {
    if (event.provider === 'ASSISTANT') suggestions.reload();
  });

  // 찾기가 끝나면 (이 화면에 있든, 다른 메뉴에 갔다 돌아왔든) 목록을 다시 불러온다.
  const finishedAt = outcome?.finishedAt;
  useEffect(() => {
    if (finishedAt) reload();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [finishedAt]);

  const detect = detection.start;

  const pending = (suggestions.data ?? []).filter((s) => s.status === 'PENDING');
  const list = pending.filter((s) => s.type === tab);
  const count = (type: Tab) => pending.filter((s) => s.type === type).length;
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const selected = list.find((s) => s.suggestionId === selectedId) ?? list[0];

  const TABS: [Tab, string, number][] = [
    ['SCHEDULE', '일정 후보', count('SCHEDULE')],
    ['TASK', '할 일 후보', count('TASK')],
  ];

  return (
    <section className="stack">
      <PageHeader
        icon={<NavIcon name="assistant" className="h-[22px] w-[22px] text-[var(--primary)]" />}
        title="AI 업무 보조"
        description={
          <>
            본인 Slack DM·Gmail에서 찾은 일정과 할 일을 확인하고, 필요한 것만 반영하세요.
            <span className="mt-0.5 block text-xs">ⓘ 승인하기 전에는 등록되지 않아요.</span>
            <span className="mt-0.5 block text-xs">DM은 본인 계정의 최근 14일 대화를 살펴보며, 원문은 팀 자료·검색에 공유되지 않아요.</span>
          </>
        }
        actions={
          <button className="btn btn-primary" onClick={detect} disabled={detecting}>
            {detecting ? '메시지 살펴보는 중...' : '↻ 새 후보 찾기'}
          </button>
        }
      />
      {notice && <div className={`alert ${notice.ok ? 'alert-success' : 'alert-error'}`}>{notice.text}</div>}
      {sourceWarnings.length > 0 && <div role="status" className="alert bg-[var(--warning-soft)] text-[var(--warning)]">
        <ul className="m-0 flex-1 pl-5">{sourceWarnings.map((warning) => <li key={warning}>{warning}</li>)}</ul>
        <Link className="btn btn-small" to={`/workspaces/${workspaceId}/integrations`}>연동 관리</Link>
      </div>}
      {approved && (
        <div className="alert alert-success">
          <span>{approved.text}</span>
          <Link to={approved.to} className="btn btn-small">
            바로 보기
          </Link>
        </div>
      )}

      <div className="tg-underline-tabs">
        {TABS.map(([t, label, n]) => (
          <button key={t} type="button" className={tab === t ? 'active' : ''} onClick={() => setTab(t)}>
            {label} <span className="badge">{n}</span>
          </button>
        ))}
      </div>

      {(
        <>
          {suggestions.loading && !suggestions.data && <Loading />}
          {suggestions.error && <ErrorBox error={suggestions.error} onRetry={suggestions.reload} />}
          {suggestions.data && (
            <div className="assistant-board">
              <div className="flex flex-col gap-4">
                <div className="card flex flex-col gap-3">
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-1.5">
                      <strong className="text-[15px]">{tab === 'SCHEDULE' ? '검토할 일정' : '검토할 할 일'}</strong>
                      <span className="badge">{list.length}</span>
                    </div>
                    <span className="text-xs text-[var(--muted)]">↕ 최근 발견순</span>
                  </div>
                  {list.length === 0 ? (
                    <div className="py-4 text-center text-[13px] text-[var(--muted)]">
                      {tab === 'SCHEDULE' ? '일정 후보가 없습니다.' : '할 일 후보가 없습니다.'} "새 후보 찾기"를 눌러 보세요.
                    </div>
                  ) : (
                    list.map((s) => (
                      <SuggestionCard
                        key={s.suggestionId}
                        suggestion={s}
                        active={s.suggestionId === selected?.suggestionId}
                        onClick={() => setSelectedId(s.suggestionId)}
                      />
                    ))
                  )}
                </div>
                <div className="card flex flex-col gap-2">
                  <strong className="text-sm">후보를 찾는 범위</strong>
                  <div className="flex items-center gap-2 text-[13px]">
                    <span className="inline-flex h-4 w-4">
                      <ServiceLogo service="slack" />
                    </span>
                    본인 1:1 DM
                  </div>
                  <div className="flex items-center gap-2 text-[13px]">
                    <span className="inline-flex h-4 w-4">
                      <ServiceLogo service="gmail" />
                    </span>
                    내 메일
                  </div>
                  <div className="text-[11px] text-[var(--muted)]">ⓘ 최근 14일의 메시지를 기준으로 정리해요.</div>
                  <div className="text-[11px] text-[var(--muted)]">
                    ⓘ 팀 Slack 채널 대화는 <Link to={`/workspaces/${workspaceId}/slack/analyses`}>논의 정리</Link>에서 다뤄요.
                  </div>
                </div>
              </div>

              <div className="card flex flex-col gap-4">
                <div className="flex items-center gap-2">
                  <strong className="text-[17px]">후보 검토</strong>
                  {selected && <span className="badge badge-primary">검토 대기</span>}
                </div>
                {selected ? (
                  <SuggestionReview
                    key={selected.suggestionId}
                    workspaceId={workspaceId}
                    suggestion={selected}
                    members={members.data ?? []}
                    onChanged={reload}
                    onApproved={(where, id) => {
                      setApproved(
                        where === 'TEAM'
                            ? { text: '팀 작업으로 등록했어요. 팀원 모두 팀 작업 목록에서 볼 수 있어요.', to: `/workspaces/${workspaceId}/tasks/${id}` }
                            : where === 'TEAM_MEETING'
                              ? { text: '회의를 만들고 그 시간으로 확정했어요. 팀 캘린더와 참여자 캘린더에 Meet 링크와 함께 등록됐어요.', to: `/workspaces/${workspaceId}/meetings/${id}` }
                            : where === 'TEAM_CALENDAR'
                              ? { text: '팀 캘린더에 일정을 등록했어요.', to: `/workspaces/${workspaceId}/calendar` }
                              : { text: '내 Google Calendar에 일정을 등록했어요.', to: `/workspaces/${workspaceId}/calendar` },
                      );
                    }}
                  />
                ) : (
                  <div className="text-[13px] text-[var(--muted)]">왼쪽에서 후보를 고르면 여기서 확인하고 승인할 수 있어요.</div>
                )}
              </div>
            </div>
          )}
        </>
      )}

    </section>
  );
}

/** 제목이 회의처럼 보이면 "회의로 등록"을 기본으로 켠다. */
const MEETING_TITLE = /회의|미팅|리허설|면담|스터디|meeting/i;

/** "2026-12-25T00:00(:00)" → minutes분 뒤 "2026-12-25T01:00" (datetime-local 값). 기본 1시간 */
function plusHour(datetime: string, minutes = 60) {
  const d = new Date(datetime.slice(0, 16));
  d.setMinutes(d.getMinutes() + minutes);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

function sourceName(s: SuggestionDTO) {
  if (s.sourceProvider === 'SLACK' && s.sourceTitle === 'Slack DM') return 'Slack DM';
  return s.sourceProvider === 'GMAIL' ? 'Gmail' : 'Slack';
}

/** 왼쪽 후보 카드 */
function SuggestionCard({
  suggestion: s,
  active,
  onClick,
}: {
  suggestion: SuggestionDTO;
  active: boolean;
  onClick: () => void;
}) {
  const when =
    s.type === 'SCHEDULE'
      ? candidateWhen(s.detectedDatetime, { date: formatDate, dateTime: formatDateTime })
      : s.dueDate
        ? `마감 ${formatDue(s.dueDate, s.dueTime)}`
        : '마감 미정';
  return (
    <button type="button" className={`assistant-cand${active ? ' active' : ''}`} onClick={onClick}>
      <div className="flex items-center justify-between gap-2">
        <span className="flex items-center gap-1.5 text-[13px] font-bold">
          <span className="inline-flex h-4 w-4">
            <ServiceLogo service={s.sourceProvider === 'GMAIL' ? 'gmail' : 'slack'} />
          </span>
          {sourceName(s)}
          {s.sourceAuthor && ` · ${s.sourceAuthor}`}
        </span>
        <span className="text-xs font-bold text-[var(--primary)]">검토 대기</span>
      </div>
      <div className="mt-2 text-base font-extrabold">{s.title}</div>
      <div className="mt-1 text-[13px] text-[var(--muted)]">📅 {when}</div>
      {s.sourceExcerpt && <div className="mt-1 line-clamp-2 text-[13px]">“{s.sourceExcerpt}”</div>}
    </button>
  );
}

/** 오른쪽 검토: 원본 메시지 + 고칠 수 있는 제목·일시(마감일) + 무시 / 승인 */
function SuggestionReview({
  workspaceId,
  suggestion,
  members,
  onChanged,
  onApproved,
}: {
  workspaceId: string;
  suggestion: SuggestionDTO;
  members: MemberResponse[];
  onChanged: () => void;
  onApproved: (where: 'TEAM' | 'CALENDAR' | 'TEAM_CALENDAR' | 'TEAM_MEETING', id: number) => void;
}) {
  const me = useLoginUser();
  /** 일정 후보: 내 캘린더(PERSONAL) / 팀 캘린더(TEAM). 할 일 후보는 팀 작업으로만 등록한다. */
  const [target, setTarget] = useState<'PERSONAL' | 'TEAM'>(suggestion.type === 'SCHEDULE' ? 'PERSONAL' : 'TEAM');
  const [assigneeId, setAssigneeId] = useState<number>(me.userId);
  /** 일정 후보: 내 Google Calendar / 팀 캘린더 */
  const [participantIds, setParticipantIds] = useState<number[]>([me.userId]);
  /** 팀 일정을 ToGather 회의로도 등록할지. 제목이 회의처럼 보이면 기본으로 켠다. */
  const [asMeeting, setAsMeeting] = useState<boolean>(MEETING_TITLE.test(suggestion.title));
  /** 끝 시각: 비워 두면 시작 1시간 뒤 */
  const [endAt, setEndAt] = useState<string>('');
  const [form, setForm] = useState({
    title: suggestion.title,
    detectedDatetime: suggestion.detectedDatetime,
    dueDate: suggestion.dueDate,
    dueTime: timeInput(suggestion.dueTime) || null,
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // 끝 시각 기본값: 메시지에 나온 일정 길이(없으면 1시간)
  const endValue = endAt || (form.detectedDatetime ? plusHour(form.detectedDatetime, suggestion.durationMinutes ?? 60) : '');
  const endInvalid = !!form.detectedDatetime && !!endValue && endValue <= form.detectedDatetime.slice(0, 16);
  const isSchedule = suggestion.type === 'SCHEDULE';
  const dirty =
    form.title !== suggestion.title ||
    form.detectedDatetime !== suggestion.detectedDatetime ||
    form.dueDate !== suggestion.dueDate ||
    form.dueTime !== (timeInput(suggestion.dueTime) || null);

  const run = async (action: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      onChanged();
    } catch (e) {
      setError(
        e instanceof ApiError && e.code === 'CONNECTION_NOT_FOUND'
          ? '개인 Google Calendar를 먼저 연동해 주세요. (연동 관리)'
          : (e as Error).message,
      );
    } finally {
      setBusy(false);
    }
  };

  // 고친 내용이 있으면 먼저 저장하고 승인한다.
  const approve = (e: FormEvent) => {
    e.preventDefault();
    void run(async () => {
      if (dirty) await updateSuggestion(workspaceId, suggestion.suggestionId, form);
      if (isSchedule && target === 'TEAM') {
        const r = await approveTeamSchedule(workspaceId, suggestion.suggestionId, participantIds, `${endValue}:00`, asMeeting);
        if (asMeeting && r.meetingId) onApproved('TEAM_MEETING', r.meetingId);
        else onApproved('TEAM_CALENDAR', r.contentRefId ?? 0);
      } else if (isSchedule) {
        const r = await approveSchedule(workspaceId, suggestion.suggestionId, `${endValue}:00`);
        onApproved('CALENDAR', r.contentRefId);
      } else {
        const r = await approveTeamTask(workspaceId, suggestion.suggestionId, assigneeId);
        onApproved('TEAM', r.taskId);
      }
    });
  };

  return (
    <form className="flex flex-col gap-3" onSubmit={approve}>
      <div className="rounded-xl bg-[var(--surface-2)] p-4">
        <div className="flex items-center justify-between gap-2 text-[13px] font-bold text-[var(--muted)]">
          <span>
            원본 메시지 · {sourceName(suggestion)}
            {suggestion.sourceAuthor && ` · ${suggestion.sourceAuthor}`}
            {suggestion.sourceCreatedAt && ` · ${formatDateTime(suggestion.sourceCreatedAt)}`}
          </span>
          {suggestion.sourceLink && (
            <a href={suggestion.sourceLink} target="_blank" rel="noreferrer">
              ↗ 원본 보기
            </a>
          )}
        </div>
        {suggestion.sourceTitle && <div className="mt-1 text-xs text-[var(--muted)]">{suggestion.sourceTitle}</div>}
        <div className="pre mt-2 text-sm">“{suggestion.sourceExcerpt ?? suggestion.title}”</div>
      </div>

      <label className="assistant-field">
        <span>{isSchedule ? '일정 제목' : '할 일'}</span>
        <input
          className="input"
          required
          maxLength={200}
          value={form.title}
          onChange={(e) => setForm({ ...form, title: e.target.value })}
        />
      </label>
      {isSchedule ? (
        <>
          <label className="assistant-field">
            <span>시작</span>
            <DateTimePicker label="일정 시작" disabled={busy} value={form.detectedDatetime?.slice(0,16)??''} onChange={value=>setForm({...form,detectedDatetime:value?`${value}:00`:null})}/>
          </label>
          {isDateOnly(form.detectedDatetime) && (
            <div className="pl-[122px] text-xs text-[var(--warning)]">메일에 시간이 없어 날짜만 채웠어요. 시간을 정해 주세요.</div>
          )}
          <label className="assistant-field">
            <span>종료</span>
            <DateTimePicker label="일정 종료" disabled={busy||!form.detectedDatetime} min={form.detectedDatetime?.slice(0,16)} invalid={endInvalid} value={endValue} onChange={setEndAt}/>
          </label>
          {endInvalid && (
            <div className="pl-[122px] text-xs text-[var(--danger)]">종료 시각은 시작 시각보다 뒤여야 해요.</div>
          )}
        </>
      ) : (
        <label className="assistant-field">
          <span>마감일</span>
          <div className="flex items-center gap-2">
            <DatePicker label="할 일 마감일" className="min-w-0 flex-1" disabled={busy} value={form.dueDate??''} onChange={value=>setForm({...form,dueDate:value||null,...(value?{}:{dueTime:null})})}/>
            <DueTimeInput label="할 일 마감 시각" disabled={busy || !form.dueDate} value={form.dueTime??''} onChange={value=>setForm({...form,dueTime:value||null})}/>
          </div>
        </label>
      )}
      <div className="assistant-field">
        <span>등록 위치</span>
        {isSchedule ? (
          <div className="segmented assistant-target">
            <button type="button" className={target === 'PERSONAL' ? 'active' : ''} onClick={() => setTarget('PERSONAL')}>
              개인 일정 (내 캘린더)
            </button>
            <button type="button" className={target === 'TEAM' ? 'active' : ''} onClick={() => setTarget('TEAM')}>
              팀 일정 (팀 캘린더)
            </button>
          </div>
        ) : (
          <div className="text-sm font-semibold">팀 작업 (팀원 모두 보기)</div>
        )}
      </div>
      {isSchedule && target === 'TEAM' && (
        <div className="assistant-field">
          <span>참여자</span>
          <div className="flex flex-wrap gap-1.5">
            {(members.length ? members : [{ userId: me.userId, name: me.name } as MemberResponse]).map((m) => {
              const on = participantIds.includes(m.userId);
              return (
                <button
                  key={m.userId}
                  type="button"
                  className={`badge cursor-pointer border-0 ${on ? 'badge-primary' : ''}`}
                  onClick={() =>
                    setParticipantIds(on ? participantIds.filter((id) => id !== m.userId) : [...participantIds, m.userId])
                  }
                >
                  {on ? '✓ ' : ''}
                  {m.name}
                  {m.userId === me.userId ? ' (나)' : ''}
                </button>
              );
            })}
          </div>
        </div>
      )}
      {isSchedule && target === 'TEAM' && (
        <label className="assistant-field cursor-pointer">
          <span>회의</span>
          <span className="flex items-center gap-2 text-sm">
            <input type="checkbox" checked={asMeeting} onChange={(e) => setAsMeeting(e.target.checked)} disabled={busy} />
            회의로 등록 (이 시간으로 바로 확정 · Meet 링크)
          </span>
        </label>
      )}
      {!isSchedule && (
        <label className="assistant-field">
          <span>담당자</span>
          <select className="input" value={assigneeId} onChange={(e) => setAssigneeId(Number(e.target.value))}>
            {(members.length ? members : [{ userId: me.userId, name: me.name } as MemberResponse]).map((m) => (
              <option key={m.userId} value={m.userId}>
                {m.name}
                {m.userId === me.userId ? ' (나)' : ''}
              </option>
            ))}
          </select>
        </label>
      )}

      {error && <div className="alert alert-error small">{error}</div>}

      <div className="flex gap-2">
        <button
          type="button"
          className="btn !h-12 !px-8"
          onClick={() => run(() => dismissSuggestion(workspaceId, suggestion.suggestionId))}
          disabled={busy}
        >
          무시
        </button>
        <button
          className="btn btn-primary !h-12 flex-1"
          disabled={busy || !form.title.trim() || (isSchedule && (!form.detectedDatetime || endInvalid))}
          title={isSchedule && !form.detectedDatetime ? '날짜와 시간을 먼저 정해 주세요' : undefined}
        >
          {busy
            ? '처리 중...'
            : isSchedule
              ? target === 'TEAM'
                ? asMeeting
                  ? '승인하고 회의 등록'
                  : '승인하고 팀 일정 등록'
                : '승인하고 내 일정 등록'
              : '승인하고 팀 작업 등록'}
        </button>
      </div>
      <div className="text-center text-xs text-[var(--muted)]">
        {isSchedule
          ? target === 'TEAM'
            ? asMeeting
              ? '👥 회의로 만들고 이 시간으로 바로 확정해요. 팀 캘린더와 참여자 캘린더에 Meet 링크와 함께 등록되고, 회의 목록에도 보여요.'
              : '📅 팀 일정은 팀 캘린더에 등록되고, 일정 화면에서 팀원 모두가 볼 수 있어요.'
            : '📅 개인 일정은 내 Google Calendar에 등록돼요.'
          : '☑ 팀 작업은 팀 작업 목록에서 팀원 모두가 볼 수 있어요.'}
      </div>
    </form>
  );
}
