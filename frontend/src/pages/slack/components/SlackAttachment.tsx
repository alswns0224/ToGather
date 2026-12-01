import { useState } from 'react';
import { Link } from 'react-router';
import { BTN_SUB } from '../../../components/ui';
import type { DriveFileStatus } from '../../drive/api';
import { DriveFolderList, useDriveUploadFolders } from '../../drive/DriveUploadFolders';
import { saveAttachmentToDrive, type Attachment } from '../api';
import { useDriveFileStatus } from './useDriveFileStatus';

const COPY_STATUS_TEXT: Record<DriveFileStatus, string> = { TRASHED: '휴지통에 있어요', DELETED: '삭제됐어요' };

/** 파일 이름의 확장자 (첨부 상자 표시용) */
function ext(name: string) {
  const m = /\.([a-z0-9]{1,5})$/i.exec(name);
  return m ? m[1].toUpperCase() : 'FILE';
}

/**
 * 메시지 첨부 파일 한 개.
 * Slack 앱에서 올린 파일은 "Drive에 저장"으로 ToGather Drive(고른 폴더)에 올릴 수 있고,
 * 저장한 뒤에는 ToGather Drive 화면에서 연다. (Slack 메시지는 그대로 둔다)
 */
export default function SlackAttachment({ workspaceId, channelId, ts, attachment }: {
  workspaceId: string;
  channelId: string;
  ts: string;
  attachment: Attachment;
}) {
  const [driveFileId, setDriveFileId] = useState(attachment.driveFileId);
  const [picking, setPicking] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const folders = useDriveUploadFolders(workspaceId, picking);
  const statuses = useDriveFileStatus(workspaceId, driveFileId ? [driveFileId] : []);
  // 저장한 Drive 파일이 휴지통으로 가거나 지워졌으면 다시 저장할 수 있게 한다.
  const copyStatus = driveFileId ? statuses[driveFileId] : undefined;
  const saved = driveFileId && !copyStatus ? driveFileId : null;
  const canSave = !!attachment.slackFileId && !!attachment.url && !saved;

  const save = async () => {
    if (!attachment.url || !folders.folderId) return;
    setSaving(true);
    setError(null);
    try {
      const result = await saveAttachmentToDrive(workspaceId, channelId, ts, attachment.url, folders.folderId);
      folders.remember();
      setDriveFileId(result.driveFileId);
      setPicking(false);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setSaving(false);
    }
  };

  const box = (
    <>
      <span className="slack-file-ext">{ext(attachment.name)}</span>
      <span className="min-w-0">
        <span className="block truncate text-xs font-bold">{attachment.name}</span>
        <span className="block text-[11px] text-[var(--muted)]">
          {saved ? 'ToGather Drive에 저장됨' : copyStatus ? `Drive에 저장한 파일이 ${COPY_STATUS_TEXT[copyStatus]}` : '첨부 파일'}
        </span>
      </span>
    </>
  );

  return (
    <div className="flex flex-wrap items-center gap-2" onClick={(e) => e.stopPropagation()}>
      {saved ? (
        <Link className="slack-file" to={`/workspaces/${workspaceId}/drive?file=${encodeURIComponent(saved)}`}>{box}</Link>
      ) : attachment.url ? (
        <a className="slack-file" href={attachment.url} target="_blank" rel="noreferrer">{box}</a>
      ) : (
        <span className="slack-file">{box}</span>
      )}
      {saved && attachment.url && (
        <a className="text-[11px] text-[var(--muted)]" href={attachment.url} target="_blank" rel="noreferrer">Slack 원본</a>
      )}
      {canSave && (
        <button type="button" className={`${BTN_SUB} !h-[28px] !px-2.5 !text-xs`}
          title="이 파일을 ToGather Drive(Google Drive 폴더)에 저장해요"
          onClick={() => { setError(null); setPicking(true); }}>
          📥 Drive에 저장
        </button>
      )}
      {picking && (
        <div className="modal-backdrop" onClick={() => !saving && setPicking(false)}>
          <div role="dialog" aria-modal="true" aria-label="저장할 폴더 고르기"
            className="w-full max-w-[420px] rounded-[18px] border border-[var(--border)] bg-[var(--surface)] p-4 shadow-[var(--shadow)]"
            onClick={(e) => e.stopPropagation()}>
            <strong className="text-[15px]">Drive에 저장</strong>
            <p className="m-0 mb-3 mt-1 break-all text-xs text-[var(--muted)]">
              Slack에 올라온 「{attachment.name}」을 고른 폴더에 저장해요. Slack 메시지는 그대로 남아요.
            </p>
            {folders.error ? (
              <p role="alert" className="m-0 text-xs text-[var(--danger)]">{folders.error}</p>
            ) : !folders.rows ? (
              <p className="m-0 text-xs text-[var(--muted)]">폴더를 불러오는 중...</p>
            ) : folders.rows.length === 0 ? (
              <p className="m-0 text-xs text-[var(--muted)]">
                연동된 Drive 폴더가 없어요. <Link to={`/workspaces/${workspaceId}/integrations`}>연동 관리</Link>에서 폴더를 먼저 골라 주세요.
              </p>
            ) : (
              <>
                <DriveFolderList rows={folders.rows} value={folders.folderId} onChange={folders.setFolderId} disabled={saving} />
                {folders.selected && <p className="m-0 mt-1.5 text-[11px] text-[var(--muted)]">저장 위치: {folders.selected.path}</p>}
              </>
            )}
            {error && <p role="alert" className="m-0 mt-2 text-xs text-[var(--danger)]">저장하지 못했어요. {error}</p>}
            <div className="mt-3 flex justify-end gap-2">
              <button type="button" className="btn btn-small" disabled={saving} onClick={() => setPicking(false)}>취소</button>
              <button type="button" className="btn btn-primary btn-small" disabled={saving || !folders.folderId}
                onClick={() => void save()}>
                {saving ? '저장 중...' : '저장'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
