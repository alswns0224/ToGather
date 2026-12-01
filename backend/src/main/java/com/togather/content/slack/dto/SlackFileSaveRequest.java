package com.togather.content.slack.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Slack 앱에서 올린 첨부 파일을 Drive에 저장한다.
 *
 * @param url      메시지 첨부의 Slack 파일 링크
 * @param folderId 저장할 Drive 폴더
 */
public record SlackFileSaveRequest(@NotBlank @Size(max = 2000) String url, @NotBlank @Size(max = 255) String folderId) {
}
