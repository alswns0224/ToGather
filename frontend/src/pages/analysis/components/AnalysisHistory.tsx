import { useEffect, useState } from 'react';
import { Link } from 'react-router';
import { getAnalyses, STATUS_TEXT, type AnalysisStatus } from '../api';
import { useAsync } from '../../../hooks/useAsync';
import { ErrorBox, Loading } from '../../../components/Status';
import { formatDateTime } from '../../../utils/date';

const STATUS_BADGE: Record<AnalysisStatus, string> = {
  CONFIRMED: 'badge-success',
  REVIEWING: 'badge-warning',
  ANALYZING: 'badge-primary',
  FAILED: 'badge-danger',
  NO_CONTENT: '',
};

/** 시안 왼쪽 칸 "분석 내역": 검색, 전체·검토 대기 탭, 스레드별 최신 분석 목록 */
export default function AnalysisHistory({
  workspaceId,
  selectedId,
  refreshKey = 0,
}: {
  workspaceId: string;
  selectedId: number | null;
  /** 바뀌면 목록을 다시 불러온다 (확정·취소 뒤 상태 반영) */
  refreshKey?: number;
}) {
  const list = useAsync(() => getAnalyses(workspaceId), [workspaceId, refreshKey]);
  const [query, setQuery] = useState('');

  // 목록에 아직 분석 중인 항목이 있으면, 끝날 때까지 몇 초마다 다시 불러온다. (끝난 뒤에도 "분석 중"으로 남지 않게)
  const reloadList = list.reload;
  const hasAnalyzing = (list.data ?? []).some(
    (a) => a.status === 'ANALYZING' || (a.previous ?? []).some((p) => p.status === 'ANALYZING'),
  );
  useEffect(() => {
    if (!hasAnalyzing) return;
    const timer = setInterval(() => reloadList(), 3000);
    return () => clearInterval(timer);
  }, [hasAnalyzing, reloadList]);
  const [filter, setFilter] = useState<'ALL' | 'PENDING'>('ALL');

  const q = query.trim().toLowerCase();
  const items = (list.data ?? []).filter(
    (a) =>
      (!q || `${a.threadTitle ?? ''} ${a.threadPreview ?? ''}`.toLowerCase().includes(q)) &&
      (filter === 'ALL' || a.status !== 'CONFIRMED'),
  );
  const pendingCount = (list.data ?? []).filter((a) => a.status !== 'CONFIRMED').length;

  return (
    <aside className="card analysis-history">
      <div className="flex items-center gap-1.5">
        <strong className="text-[15px]">분석 내역</strong>
        <span className="badge">{list.data?.length ?? 0}</span>
      </div>
      <input
        className="input"
        aria-label="논의 검색"
        placeholder="논의 검색"
        value={query}
        onChange={(e) => setQuery(e.target.value)}
      />
      <div className="segmented">
        <button type="button" className={filter === 'ALL' ? 'active' : ''} onClick={() => setFilter('ALL')}>
          전체
        </button>
        <button type="button" className={filter === 'PENDING' ? 'active' : ''} onClick={() => setFilter('PENDING')}>
          검토 대기{pendingCount > 0 ? ` ${pendingCount}` : ''}
        </button>
      </div>

      {list.loading && !list.data && <Loading className="px-2 py-2" />}
      {list.error && <ErrorBox error={list.error} onRetry={list.reload} />}
      {list.data && items.length === 0 && (
        <div className="small muted">
          {filter === 'PENDING' ? '검토할 논의 정리가 없습니다.' : '논의 정리가 없습니다.'}
        </div>
      )}

      <div className="analysis-history-list">
        {items.map((a) => (
          <div key={a.analysisId} className="flex flex-col gap-1">
            <Link
              to={`/workspaces/${workspaceId}/slack/analysis/${a.analysisId}`}
              aria-current={a.analysisId === selectedId ? 'page' : undefined}
              className={`analysis-history-item${a.analysisId === selectedId ? ' active' : ''}`}
            >
              <div className="text-[13px] font-bold">{a.threadTitle ?? '제목 없는 스레드'}</div>
              <div className="mt-[3px] text-[11px] text-[var(--muted)]">
                {formatDateTime(a.createdAt)} · 항목 {a.itemCount}개{a.auto ? ' · 자동' : ''}
              </div>
              <span className={`badge ${STATUS_BADGE[a.status]} mt-[5px] !text-[10px]`}>{STATUS_TEXT[a.status]}</span>
            </Link>
            {/* 같은 스레드를 다시 분석해도 이전 결과로 돌아가 이어서 작업할 수 있게 */}
            {(a.previous ?? []).map((p) => (
              <Link
                key={p.analysisId}
                to={`/workspaces/${workspaceId}/slack/analysis/${p.analysisId}`}
                aria-current={p.analysisId === selectedId ? 'page' : undefined}
                className={`ml-3 flex items-center gap-1.5 rounded-lg border-l-2 py-1 pl-2.5 pr-2 text-[11px] no-underline transition ${
                  p.analysisId === selectedId
                    ? 'border-[var(--primary)] bg-[var(--primary-soft)] font-bold text-[var(--primary)]'
                    : 'border-[var(--border)] text-[var(--muted)] hover:bg-[var(--surface-2)] hover:text-[var(--text)]'
                }`}
              >
                <span className="flex-1 truncate">
                  ↳ 이전 분석 #{p.analysisId} · {formatDateTime(p.createdAt)} · 항목 {p.itemCount}개
                </span>
                <span className={`badge ${STATUS_BADGE[p.status]} !text-[10px]`}>{STATUS_TEXT[p.status]}</span>
              </Link>
            ))}
          </div>
        ))}
      </div>
    </aside>
  );
}
