package com.togather.content.slack.dto;

/**
 * 메시지 첨부 파일.
 *
 * @param slackFileId Slack에 올린 파일이면 파일 ID (ToGather에서 Drive에 저장할 수 있다), 아니면 null
 * @param driveFileId ToGather에서 Drive에 저장했으면 그 Drive 파일 ID
 */
public record SlackAttachmentResponse(String name, String url, String slackFileId, String driveFileId) {
}
