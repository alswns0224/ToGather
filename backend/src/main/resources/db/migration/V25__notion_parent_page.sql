-- Notion 문서 목록을 Notion처럼 계층으로 보여 주기 위해, 이 페이지를 담고 있는 페이지의 Notion ID를 저장한다.
-- (최상위 페이지거나 데이터베이스 대상의 행이면 NULL. 다음 동기화 때 채워진다)
ALTER TABLE content_ref ADD COLUMN parent_origin_id VARCHAR(255);
