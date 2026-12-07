import { Link, useParams } from 'react-router';
import { DRIVE_FILE_STATUS_TEXT } from '../../drive/api';
import { emojify } from '../../../utils/slackEmoji';
import { useDriveFileStatus } from './useDriveFileStatus';

// Slack 본문의 링크 표기(<https://주소|이름>, <https://주소>)를 눌러 열 수 있는 링크로 보여 준다.
// (예: 파일을 첨부해 보내면 "📎 <ToGather Drive 주소|파일 이름>"이 붙는다. 예전 메시지는 Google Drive 주소)
// Drive 파일 링크는 Google Drive 대신 ToGather Drive 화면에서 그 파일을 열고,
// 파일이 휴지통으로 가거나 지워졌으면 링크는 남기되 "휴지통으로 이동된 파일 / 삭제된 파일"을 표시한다.
const LINK = /<(https?:\/\/[^|>\s]+)(?:\|([^>]*))?>/g;
// Slack이 📎를 ":paperclip:"로 바꿔 돌려주므로 둘 다 지운다.
const PAPERCLIP = /(?::paperclip:|📎)[ \t]*/g;

/**
 * Drive 파일 ID를 꺼낸다.
 * - ToGather 링크: {앱 주소}/workspaces/{ID}/drive?file={파일 ID}
 * - Google Drive 링크: drive.google.com/file/d/{id}, docs.google.com/.../d/{id}, ...?id={id}
 */
function driveFileId(url: string): string | null {
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    return null;
  }
  if (/^\/workspaces\/\d+\/drive\/?$/.test(parsed.pathname)) return parsed.searchParams.get('file');
  if (!/^(drive|docs)\.google\.com$/.test(parsed.hostname)) return null;
  const fromPath = parsed.pathname.match(/\/d\/([\w-]+)/)?.[1];
  return fromPath ?? parsed.searchParams.get('id');
}

export default function SlackText({ text }: { text: string }) {
  const { workspaceId } = useParams();
  const parts: (string | { url: string; label: string; fileId: string | null })[] = [];
  let last = 0;
  for (const match of text.matchAll(LINK)) {
    const at = match.index ?? 0;
    if (at > last) parts.push(text.slice(last, at));
    parts.push({ url: match[1], label: match[2]?.trim() || match[1], fileId: workspaceId ? driveFileId(match[1]) : null });
    last = at + match[0].length;
  }
  if (last < text.length) parts.push(text.slice(last));

  const fileIds = parts.flatMap((part) => (typeof part !== 'string' && part.fileId ? [part.fileId] : []));
  const statuses = useDriveFileStatus(workspaceId, fileIds);

  return (
    <>
      {parts.map((part, i) => {
        if (typeof part === 'string') return emojify(part.replace(PAPERCLIP, ''));
        if (!part.fileId) {
          return (
            <a key={i} href={part.url} target="_blank" rel="noreferrer" onClick={(e) => e.stopPropagation()}>
              {part.label}
            </a>
          );
        }
        const status = statuses[part.fileId];
        return (
          <span key={i}>
            <Link to={`/workspaces/${workspaceId}/drive?file=${encodeURIComponent(part.fileId)}`}
              onClick={(e) => e.stopPropagation()}
              className={status ? 'text-[var(--muted)] line-through' : undefined}
              title={status ? `${DRIVE_FILE_STATUS_TEXT[status]}예요. 눌러서 자세히 볼 수 있어요.` : undefined}>
              {part.label}
            </Link>
            {status && (
              <span className={`badge ml-1.5 ${status === 'DELETED' ? 'badge-danger' : 'badge-warning'}`}>
                {DRIVE_FILE_STATUS_TEXT[status]}
              </span>
            )}
          </span>
        );
      })}
    </>
  );
}
