-- Slack 앱에서 올린 파일을 ToGather에서 Drive에 저장한 기록. 같은 파일을 두 번 올리지 않고, 메시지에 저장된 Drive 파일을 보여 준다.
CREATE TABLE slack_file_drive_copy (
    copy_id       BIGSERIAL    PRIMARY KEY,
    workspace_id  BIGINT       NOT NULL REFERENCES workspace (workspace_id) ON DELETE CASCADE,
    slack_file_id VARCHAR(64)  NOT NULL,
    drive_file_id VARCHAR(255) NOT NULL,
    saved_by      BIGINT,
    saved_at      TIMESTAMP    NOT NULL,
    UNIQUE (workspace_id, slack_file_id)
);
