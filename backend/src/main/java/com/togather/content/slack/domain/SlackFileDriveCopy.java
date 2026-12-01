package com.togather.content.slack.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Slack 앱에서 올린 파일을 ToGather에서 Drive에 저장한 기록 */
@Getter
@Entity
@Table(name = "slack_file_drive_copy")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SlackFileDriveCopy {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long copyId;

    private Long workspaceId;

    private String slackFileId;

    private String driveFileId;

    private Long savedBy;

    private LocalDateTime savedAt;

    public SlackFileDriveCopy(Long workspaceId, String slackFileId, String driveFileId, Long savedBy,
                              LocalDateTime savedAt) {
        this.workspaceId = workspaceId;
        this.slackFileId = slackFileId;
        this.driveFileId = driveFileId;
        this.savedBy = savedBy;
        this.savedAt = savedAt;
    }

    /** 저장한 Drive 파일이 지워져 다시 저장했을 때 */
    public void replace(String driveFileId, Long savedBy, LocalDateTime savedAt) {
        this.driveFileId = driveFileId;
        this.savedBy = savedBy;
        this.savedAt = savedAt;
    }
}
