import { useEffect, useState } from 'react';
import { getDriveFileStatuses, type DriveFileStatus } from '../../drive/api';

// 메시지마다 따로 묻지 않도록, 같은 순간에 요청된 파일 ID를 모아 한 번에 묻고 잠시 기억한다.
const TTL_MS = 60_000;
const cache = new Map<string, { status: DriveFileStatus | null; at: number }>();
const pending = new Map<string, Set<string>>(); // workspaceId → 물어볼 파일 ID
const waiters = new Set<() => void>();
let timer: ReturnType<typeof setTimeout> | null = null;

const key = (workspaceId: string, fileId: string) => `${workspaceId}:${fileId}`;

function flush() {
  timer = null;
  const batches = [...pending.entries()];
  pending.clear();
  Promise.all(batches.map(async ([workspaceId, ids]) => {
    const list = [...ids];
    try {
      const result = await getDriveFileStatuses(workspaceId, list);
      list.forEach((id) => cache.set(key(workspaceId, id), { status: result[id] ?? null, at: Date.now() }));
    } catch {
      // 상태를 못 받으면 표시 없이 링크만 보여 준다.
      list.forEach((id) => cache.set(key(workspaceId, id), { status: null, at: Date.now() }));
    }
  })).finally(() => waiters.forEach((notify) => notify()));
}

function request(workspaceId: string, ids: string[]) {
  const missing = ids.filter((id) => {
    const hit = cache.get(key(workspaceId, id));
    return !hit || Date.now() - hit.at > TTL_MS;
  });
  if (missing.length === 0) return;
  const set = pending.get(workspaceId) ?? new Set<string>();
  missing.forEach((id) => set.add(id));
  pending.set(workspaceId, set);
  timer ??= setTimeout(flush, 30);
}

/** Slack 메시지에 붙은 Drive 파일들의 상태 (휴지통·삭제). 정상 파일은 결과에 없다. */
export function useDriveFileStatus(workspaceId: string | undefined, fileIds: string[]) {
  const ids = fileIds.join('|');
  const read = () => {
    const out: Record<string, DriveFileStatus> = {};
    if (!workspaceId) return out;
    fileIds.forEach((id) => {
      const status = cache.get(key(workspaceId, id))?.status;
      if (status) out[id] = status;
    });
    return out;
  };
  const [statuses, setStatuses] = useState(read);
  useEffect(() => {
    if (!workspaceId || fileIds.length === 0) return;
    const notify = () => setStatuses(read());
    waiters.add(notify);
    request(workspaceId, fileIds);
    notify();
    return () => { waiters.delete(notify); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [workspaceId, ids]);
  return statuses;
}
