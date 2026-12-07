-- 발표 자료 화면 캡처용 시연 데이터 (perf 전용 내장 DB 54330에만 넣는다. 실제 외부 계정과 무관)
-- 사용자 1 백민준 / 2 이찬서 / 3 정철준(팀장). 메일 주소는 가짜(@togather.local)
BEGIN;
TRUNCATE users, workspace RESTART IDENTITY CASCADE;

INSERT INTO users (google_sub, email, name, created_at, updated_at) VALUES
 ('demo-1', 'minjun@togather.local', '백민준', now(), now()),
 ('demo-2', 'chanseo@togather.local', '이찬서', now(), now()),
 ('demo-3', 'cheoljun@togather.local', '정철준', now(), now());
INSERT INTO workspace (name, description, created_at, updated_at) VALUES ('캡스톤 ToGather', '최종 발표 준비', now(), now());
INSERT INTO workspace_member (workspace_id, user_id, role, created_at, updated_at) VALUES
 (1, 3, 'OWNER', now(), now()), (1, 1, 'MEMBER', now(), now()), (1, 2, 'MEMBER', now(), now());

-- Slack #최종발표 스레드 (1 = 루트)
INSERT INTO content_ref (workspace_id, provider, content_type, origin_id, channel_id, content, created_at, last_modified_at, author_external_id, author_name) VALUES
 (1, 'SLACK', 'MESSAGE', 'demo-0', 'C_DEMO', '최종발표 준비 얘기 여기서 정리하자. 최종발표 PPT는 이번 주 금요일까지 드라이브에 올리자', '2026-11-28 16:33', '2026-11-28 16:33', 'U3', '정철준'),
 (1, 'SLACK', 'MESSAGE', 'demo-1', 'C_DEMO', '시연 준비는 철준이가, 성능 측정은 민준이가 맡아줘', '2026-11-28 16:34', '2026-11-28 16:34', 'U2', '이찬서'),
 (1, 'SLACK', 'MESSAGE', 'demo-2', 'C_DEMO', '부하 테스트는 k6로 하자. 50명 기준이면 충분할 듯', '2026-11-28 16:35', '2026-11-28 16:35', 'U1', '백민준'),
 (1, 'SLACK', 'MESSAGE', 'demo-3', 'C_DEMO', '다음 주 화요일 오후 3시에 리허설 하자, 2시간 정도', '2026-11-28 16:36', '2026-11-28 16:36', 'U1', '백민준'),
 (1, 'SLACK', 'MESSAGE', 'demo-4', 'C_DEMO', '질의응답 대비 문서는 누가 할지 아직 못 정했음', '2026-11-28 16:37', '2026-11-28 16:37', 'U2', '이찬서');
UPDATE content_ref SET parent_ref_id = 1 WHERE content_ref_id BETWEEN 2 AND 5;

-- Notion (6, 7), Drive (8, 9, 10)
INSERT INTO content_ref (workspace_id, provider, content_type, origin_id, channel_id, title, content, created_at, last_modified_at) VALUES
 (1, 'NOTION', 'PAGE', 'demo-notion-1', 'N_DEMO', '#최종발표 논의 정리 (2026-11-28)', '결정사항: 부하 테스트는 k6로 50명 기준. 후속 작업: PPT 업로드, 성능 측정. 미결: 질의응답 문서 담당', '2026-11-28 17:04', '2026-11-28 17:04'),
 (1, 'NOTION', 'PAGE', 'demo-notion-2', 'N_DEMO', '성능 시험 계획', '설계서 1.3 성능 요구사항 P1~P7, k6·Playwright로 측정', '2026-11-27 21:10', '2026-11-27 21:10');
INSERT INTO content_ref (workspace_id, provider, content_type, origin_id, channel_id, title, content, created_at, last_modified_at, file_size) VALUES
 (1, 'GOOGLE_DRIVE', 'FILE', 'demo-file-1', 'F_DEMO', '성능시험_보고서.pdf', '성능 시험 결과 보고서', '2026-11-29 18:10', '2026-11-29 18:10', 412000),
 (1, 'GOOGLE_DRIVE', 'FILE', 'demo-file-2', 'F_DEMO', '부하테스트_결과.xlsx', 'k6 결과 정리', '2026-11-29 17:40', '2026-11-29 17:40', 38000),
 (1, 'GOOGLE_DRIVE', 'FILE', 'demo-file-3', 'F_DEMO', '발표자료_초안.pptx', '최종 발표 초안', '2026-11-28 20:32', '2026-11-28 20:32', 55700);

-- 백민준의 Gmail (11, 12, 13)
INSERT INTO content_ref (workspace_id, owner_user_id, provider, content_type, origin_id, title, content, created_at, last_modified_at, author_name, author_external_id) VALUES
 (1, 1, 'GMAIL', 'MAIL', 'demo-mail-1', '최종발표 리허설 안내', '최종발표 리허설은 12월 3일(수) 14시에 진행합니다.', '2026-11-29 09:12', '2026-11-29 09:12', '캡스톤 운영', 'office@togather.local'),
 (1, 1, 'GMAIL', 'MAIL', 'demo-mail-2', '발표자료 제출 안내', '발표자료는 12월 1일까지 인터넷디스크에 업로드해 주세요.', '2026-11-29 09:15', '2026-11-29 09:15', '캡스톤 운영', 'office@togather.local'),
 (1, 1, 'GMAIL', 'MAIL', 'demo-mail-3', '최종보고서 제출 일정', '최종보고서 제출 일정은 추후 공지합니다.', '2026-11-29 09:20', '2026-11-29 09:20', '캡스톤 운영', 'office@togather.local');

-- 논의 분석 (확정)
INSERT INTO discussion_analysis (content_ref_id, status, requested_by, analyzed_until, created_at, updated_at)
VALUES (1, 'CONFIRMED', 3, '2026-11-28 16:37', '2026-11-28 17:00', '2026-11-28 17:04');
INSERT INTO analysis_item (analysis_id, item_type, content, is_undetermined, suggested_assignee_id, suggested_due_date, suggested_due_time, created_at, updated_at) VALUES
 (1, 'DECISION', '부하 테스트는 k6로 50명 기준으로 한다', false, NULL, NULL, NULL, now(), now()),
 (1, 'FOLLOW_UP', '성능 측정 결과 정리', false, 1, '2026-12-03', '18:00', now(), now()),
 (1, 'FOLLOW_UP', '최종발표 PPT 드라이브 업로드', false, 3, '2026-12-04', '18:00', now(), now()),
 (1, 'OPEN_ISSUE', '질의응답 대비 문서 담당자 미정', true, NULL, NULL, NULL, now(), now());
INSERT INTO analysis_evidence (item_id, content_ref_id, created_at, updated_at) VALUES
 (1, 3, now(), now()), (2, 2, now(), now()), (2, 3, now(), now()), (3, 1, now(), now()), (4, 5, now(), now());

-- 팀 작업
INSERT INTO task (workspace_id, title, description, due_date, due_time, status, assignee_id, origin_analysis_item_id, created_at, updated_at) VALUES
 (1, '성능 측정 결과 정리', 'k6 50명 부하 시험과 페이지 로딩 측정 결과를 보고서로 정리', '2026-12-03', '18:00', 'IN_PROGRESS', 1, 2, '2026-11-28 17:04', now()),
 (1, '최종발표 PPT 드라이브 업로드', '발표 자료 최종본 업로드', '2026-12-04', '18:00', 'IN_PROGRESS', 3, 3, '2026-11-28 17:04', now()),
 (1, '시연 시나리오 리허설', '10분 시연 흐름 점검', '2026-12-02', NULL, 'IN_PROGRESS', 3, NULL, '2026-11-27 10:00', now()),
 (1, '질의응답 대비 문서', '예상 질문과 답변 정리', '2026-12-05', NULL, 'IN_PROGRESS', 2, NULL, '2026-11-28 18:00', now()),
 (1, 'Drive 업로드 버그 수정', NULL, '2026-11-26', NULL, 'DONE', 2, NULL, '2026-11-24 10:00', now());
INSERT INTO task_deliverable (task_id, name, ext, file_id, file_name, submitted_by, submitted_at, is_submitted, created_at, updated_at) VALUES
 (1, '성능 보고서', 'pdf', 'demo-file-1', '성능시험_보고서.pdf', 1, '2026-11-29 18:10', true, now(), now()),
 (1, '부하 테스트 결과', 'xlsx', 'demo-file-2', '부하테스트_결과.xlsx', 1, '2026-11-29 17:40', true, now(), now()),
 (1, '발표 슬라이드', 'pptx', NULL, NULL, NULL, NULL, false, now(), now()),
 (2, '발표 자료 최종본', 'pptx', NULL, NULL, NULL, NULL, false, now(), now());
INSERT INTO task_content_link (task_id, content_ref_id, link_type, created_at, updated_at) VALUES
 (1, 3, 'REFERENCE', now(), now()), (1, 2, 'REFERENCE', now(), now()), (1, 7, 'REFERENCE', now(), now()), (1, 6, 'REFERENCE', now(), now()), (1, 10, 'REFERENCE', now(), now()),
 (2, 1, 'REFERENCE', now(), now()), (2, 10, 'REFERENCE', now(), now());

-- 회의 (시간 투표 중)
INSERT INTO meeting (workspace_id, title, duration_minutes, candidate_start_at, candidate_end_at, meeting_mode, status, created_by, created_at, updated_at)
VALUES (1, '최종발표 리허설', 120, '2026-12-01 09:00', '2026-12-05 22:00', '온라인', 'SCHEDULING', 3, '2026-11-28 17:05', now());
INSERT INTO meeting_participant (meeting_id, user_id, has_responded, created_at, updated_at) VALUES
 (1, 1, true, now(), now()), (1, 2, true, now(), now()), (1, 3, true, now(), now());
INSERT INTO meeting_agenda (meeting_id, task_id, order_no, created_at, updated_at) VALUES (1, 1, 1, now(), now()), (1, 4, 2, now(), now());
-- 30분 칸: d = 0(월 12/1) ~ 4(금 12/5), c = 0(9:00) ~ 25(21:30)
INSERT INTO availability_slot (meeting_id, user_id, preference, source, start_at, end_at, created_at, updated_at)
SELECT 1, u, CASE WHEN np THEN 'NOT_PREFERRED' ELSE 'AVAILABLE' END, 'MANUAL',
       timestamp '2026-12-01 09:00' + (d || ' days')::interval + (c * 30 || ' minutes')::interval,
       timestamp '2026-12-01 09:30' + (d || ' days')::interval + (c * 30 || ' minutes')::interval, now(), now()
FROM (
  SELECT 1 u, d, c, (d = 3) np FROM generate_series(0, 4) d, generate_series(8, 18) c WHERE d <> 4
  UNION ALL SELECT 2, d, c, (c >= 16) FROM generate_series(1, 3) d, generate_series(6, 18) c
  UNION ALL SELECT 3, d, c, (d = 4) FROM generate_series(0, 4) d, generate_series(2, 15) c WHERE d IN (1, 2, 4)
) x;

-- AI 업무 보조 후보 (백민준)
INSERT INTO suggestion (owner_user_id, type, status, source_content_ref_id, title, detected_datetime, due_date, due_time, duration_minutes, created_at, updated_at) VALUES
 (1, 'SCHEDULE', 'PENDING', 11, '최종발표 리허설', '2026-12-03 14:00', NULL, NULL, 60, now(), now()),
 (1, 'SCHEDULE', 'PENDING', 13, '최종보고서 제출', NULL, NULL, NULL, NULL, now(), now()),
 (1, 'TASK', 'PENDING', 12, '발표자료 인터넷디스크 업로드', NULL, '2026-12-01', '23:59', NULL, now(), now());
COMMIT;
ANALYZE;
SELECT (SELECT count(*) FROM task) tasks, (SELECT count(*) FROM availability_slot) slots, (SELECT count(*) FROM suggestion) sugg;
