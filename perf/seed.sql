-- ToGather 성능 시험 시드 데이터 (perf 전용 내장 DB, 54330). 개발·운영 DB에 넣지 않는다.
-- 다시 넣을 때: 이 파일 전체를 다시 실행한다 (맨 앞에서 perf 데이터를 비운다).
-- 외부 연동(service_connection)은 만들지 않는다 → 외부 API를 부르지 않는다.

BEGIN;

TRUNCATE users, workspace RESTART IDENTITY CASCADE;

-- 사용자 50명 (perf-01 ~ perf-50, 가짜 메일 주소)
INSERT INTO users (google_sub, email, name, created_at, updated_at)
SELECT 'perf-' || lpad(n::text, 2, '0'), 'perf' || lpad(n::text, 2, '0') || '@perf.local',
       '성능사용자' || lpad(n::text, 2, '0'), now(), now()
FROM generate_series(1, 50) n;

INSERT INTO workspace (name, description, created_at, updated_at)
VALUES ('PERF 성능시험', '성능 시험용 워크스페이스', now(), now());

INSERT INTO workspace_member (workspace_id, user_id, role, created_at, updated_at)
SELECT 1, n, CASE WHEN n = 1 THEN 'OWNER' ELSE 'MEMBER' END, now(), now()
FROM generate_series(1, 50) n;

-- Slack: 스레드 100개 × 메시지 20개 (루트 1 + 답글 19). 루트 ID = (t-1)*20+1
INSERT INTO content_ref (workspace_id, provider, content_type, origin_id, channel_id, content, title,
                         created_at, last_modified_at, author_external_id, author_name)
SELECT 1, 'SLACK', 'MESSAGE', 'perf-' || t || '-' || m, 'C_PERF',
       CASE WHEN m = 0 THEN '[스레드 ' || t || '] 성능 시험 논의 시작: 발표 자료 준비, 회의 일정, 역할 분담을 정해요.'
            ELSE '성능 시험 메시지 ' || t || '-' || m || ' 다음 주까지 초안 정리하고 금요일에 회의해요. 자료는 드라이브에 올릴게요.' END,
       NULL,
       timestamp '2026-11-01 09:00' + (t || ' hours')::interval + (m * 5 || ' minutes')::interval,
       timestamp '2026-11-01 09:00' + (t || ' hours')::interval + (m * 5 || ' minutes')::interval,
       'U_PERF' || lpad((((t + m) % 50) + 1)::text, 2, '0'),
       '성능사용자' || lpad((((t + m) % 50) + 1)::text, 2, '0')
FROM generate_series(1, 100) t, generate_series(0, 19) m
ORDER BY t, m;

UPDATE content_ref c SET parent_ref_id = r.content_ref_id
FROM content_ref r
WHERE c.provider = 'SLACK' AND r.provider = 'SLACK'
  AND r.origin_id = split_part(c.origin_id, '-', 1) || '-' || split_part(c.origin_id, '-', 2) || '-0'
  AND c.content_ref_id <> r.content_ref_id;

-- Notion 페이지 200개 (본문 500~3,000자). ID 2001~2200
INSERT INTO content_ref (workspace_id, provider, content_type, origin_id, channel_id, content, title,
                         created_at, last_modified_at)
SELECT 1, 'NOTION', 'PAGE', 'perf-notion-' || n, 'N_PERF',
       repeat('성능 시험 노션 문서 ' || n || ' 회의록과 요구사항 정리 내용입니다. ', 10 + (n % 50)),
       '성능 시험 문서 ' || n,
       timestamp '2026-10-01 10:00' + (n || ' hours')::interval,
       timestamp '2026-10-01 10:00' + (n || ' hours')::interval
FROM generate_series(1, 200) n;

-- Drive 파일 300개. ID 2201~2500
INSERT INTO content_ref (workspace_id, provider, content_type, origin_id, channel_id, content, title,
                         created_at, last_modified_at, file_size)
SELECT 1, 'GOOGLE_DRIVE', 'FILE', 'perf-file-' || n, 'F_PERF',
       '성능 시험 파일 ' || n || ' 본문 일부: 발표 자료와 보고서 초안.',
       '성능시험_자료_' || n || CASE n % 3 WHEN 0 THEN '.pdf' WHEN 1 THEN '.docx' ELSE '.pptx' END,
       timestamp '2026-10-15 10:00' + (n || ' hours')::interval,
       timestamp '2026-10-15 10:00' + (n || ' hours')::interval,
       100000 + n * 1000
FROM generate_series(1, 300) n;

-- 팀 작업 300개 (DONE 30% = n % 10 < 3)
INSERT INTO task (workspace_id, title, description, due_date, due_time, status, assignee_id, created_at, updated_at)
SELECT 1, '성능 시험 작업 ' || n, '성능 시험용 작업 설명 ' || n,
       date '2026-11-20' + (n % 40),
       CASE WHEN n % 2 = 0 THEN time '18:00' END,
       CASE WHEN n % 10 < 3 THEN 'DONE' ELSE 'IN_PROGRESS' END,
       ((n - 1) % 50) + 1,
       timestamp '2026-11-01 09:00' + (n || ' hours')::interval, now()
FROM generate_series(1, 300) n;

-- 산출물: 작업당 0~4개 (n % 5). DONE 작업은 모두 제출, 진행 중 작업은 첫 산출물은 미제출·나머지 절반 제출
INSERT INTO task_deliverable (task_id, name, ext, file_id, file_name, submitted_by, submitted_at, is_submitted,
                              created_at, updated_at)
SELECT t.task_id, '산출물 ' || k, 'pdf',
       CASE WHEN s THEN 'perf-file-' || (((t.task_id * 7 + k) % 300) + 1) END,
       CASE WHEN s THEN '성능시험_자료_' || (((t.task_id * 7 + k) % 300) + 1) || '.pdf' END,
       CASE WHEN s THEN t.assignee_id END,
       CASE WHEN s THEN now() END,
       s, now(), now()
FROM task t
CROSS JOIN LATERAL generate_series(1, t.task_id % 5) k
CROSS JOIN LATERAL (SELECT (t.status = 'DONE' OR (k > 1 AND k % 2 = 0)) AS s) x;

-- 산출물이 없는 DONE 작업은 그대로 두고, 산출물이 있는 작업은 상태를 산출물에 맞춘다 (V10 규칙)
UPDATE task t SET status = CASE WHEN e.all_done THEN 'DONE' ELSE 'IN_PROGRESS' END
FROM (SELECT task_id, bool_and(is_submitted) all_done FROM task_deliverable GROUP BY task_id) e
WHERE t.task_id = e.task_id;

-- 관련 자료: 작업당 10개 (Slack 5, Notion 3, Drive 2)
INSERT INTO task_content_link (task_id, content_ref_id, link_type, created_at, updated_at)
SELECT t.task_id, c.id, 'REFERENCE', now(), now()
FROM task t
CROSS JOIN LATERAL (
    SELECT DISTINCT id FROM (
        SELECT ((t.task_id * 13 + j * 101) % 2000) + 1 AS id FROM generate_series(1, 5) j
        UNION ALL SELECT 2001 + ((t.task_id * 7 + j * 37) % 200) FROM generate_series(1, 3) j
        UNION ALL SELECT 2201 + ((t.task_id * 11 + j * 53) % 300) FROM generate_series(1, 2) j
    ) ids
) c;

-- 회의 30개: 1~20 SCHEDULING, 21~30 CONFIRMED. 후보 기간 7일 (9~22시), 60분
INSERT INTO meeting (workspace_id, title, duration_minutes, candidate_start_at, candidate_end_at, meeting_mode,
                     status, start_at, created_by, created_at, updated_at)
SELECT 1, '성능 시험 회의 ' || n, 60,
       date_trunc('day', now()) + interval '1 day 9 hours',
       date_trunc('day', now()) + interval '7 days 22 hours',
       'ONLINE',
       CASE WHEN n <= 20 THEN 'SCHEDULING' ELSE 'CONFIRMED' END,
       CASE WHEN n > 20 THEN date_trunc('day', now()) + ((n - 20) || ' days')::interval + interval '14 hours' END,
       ((n - 1) % 50) + 1, now(), now()
FROM generate_series(1, 30) n;

-- 참여자: 회의당 10명 (만든 사람 포함), 앞 5명 응답
INSERT INTO meeting_participant (meeting_id, user_id, has_responded, created_at, updated_at)
SELECT m, (((m - 1) + i * 5) % 50) + 1, i < 5, now(), now()
FROM generate_series(1, 30) m, generate_series(0, 9) i;

-- 가용 시간: 응답한 참여자마다 30분 칸 약 150개 (후보 기간 하루 26칸 × 7일 = 182칸 중)
INSERT INTO availability_slot (meeting_id, user_id, preference, source, start_at, end_at, created_at, updated_at)
SELECT p.meeting_id, p.user_id,
       CASE WHEN (d * 26 + c + p.user_id) % 4 = 0 THEN 'NOT_PREFERRED' ELSE 'AVAILABLE' END,
       'MANUAL',
       date_trunc('day', now()) + ((d + 1) || ' days')::interval + interval '9 hours' + (c * 30 || ' minutes')::interval,
       date_trunc('day', now()) + ((d + 1) || ' days')::interval + interval '9 hours' + ((c + 1) * 30 || ' minutes')::interval,
       now(), now()
FROM meeting_participant p
JOIN meeting mt ON mt.meeting_id = p.meeting_id AND mt.status = 'SCHEDULING'
CROSS JOIN generate_series(0, 6) d
CROSS JOIN generate_series(0, 25) c
WHERE p.has_responded AND (d * 26 + c + p.user_id) % 6 <> 0;

-- 안건: 회의당 2~3개 (진행 중 작업)
INSERT INTO meeting_agenda (meeting_id, task_id, order_no, created_at, updated_at)
SELECT m, t, row_number() OVER (PARTITION BY m ORDER BY t), now(), now()
FROM (
    SELECT m, (SELECT task_id FROM task WHERE status = 'IN_PROGRESS' ORDER BY task_id OFFSET ((m * 7 + k * 3) % 150) LIMIT 1) t
    FROM generate_series(1, 30) m, generate_series(1, 2 + m % 2) k
) a
GROUP BY m, t;

-- 논의 분석 50개 (스레드 1~50 루트), 항목 5개씩, 근거 2개씩
INSERT INTO discussion_analysis (content_ref_id, status, requested_by, analyzed_until, created_at, updated_at)
SELECT (t - 1) * 20 + 1, CASE WHEN t % 2 = 0 THEN 'CONFIRMED' ELSE 'REVIEWING' END,
       ((t - 1) % 50) + 1, timestamp '2026-11-02 00:00', now(), now()
FROM generate_series(1, 50) t;

INSERT INTO analysis_item (analysis_id, item_type, content, is_undetermined, suggested_assignee_id, suggested_due_date,
                           created_at, updated_at)
SELECT a, (ARRAY['DECISION', 'FOLLOW_UP', 'OPEN_ISSUE', 'FOLLOW_UP', 'DECISION'])[i],
       '성능 시험 분석 항목 ' || a || '-' || i, false,
       CASE WHEN i IN (2, 4) THEN ((a + i) % 50) + 1 END,
       CASE WHEN i IN (2, 4) THEN date '2026-12-01' + i END,
       now(), now()
FROM generate_series(1, 50) a, generate_series(1, 5) i;

INSERT INTO analysis_evidence (item_id, content_ref_id, created_at, updated_at)
SELECT it.item_id, (it.analysis_id - 1) * 20 + 1 + ((it.item_id + e * 3) % 20), now(), now()
FROM analysis_item it, generate_series(1, 2) e;

COMMIT;

ANALYZE;

SELECT (SELECT count(*) FROM users) users, (SELECT count(*) FROM task) tasks,
       (SELECT count(*) FROM task_deliverable) deliverables, (SELECT count(*) FROM task_content_link) links,
       (SELECT count(*) FROM content_ref) contents, (SELECT count(*) FROM meeting) meetings,
       (SELECT count(*) FROM availability_slot) slots, (SELECT count(*) FROM meeting_agenda) agendas,
       (SELECT count(*) FROM discussion_analysis) analyses, (SELECT count(*) FROM analysis_item) items,
       (SELECT count(*) FROM analysis_evidence) evidences;
