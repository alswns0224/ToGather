package com.togather.content.notion.dto;

import java.time.LocalDateTime;

/**
 * UI-05 문서 목록 한 줄
 *
 * @param fromAnalysis 결정사항 정리(B-08)로 만든 문서인지 (구분 표시)
 * @param parentPageId 이 문서를 담고 있는 페이지의 Notion ID (목록에 없는 페이지면 최상위로 보여 준다)
 */
public record NotionPageResponse(Long contentRefId, String pageId, String databaseId, String title,
                                 LocalDateTime lastModifiedAt, String deepLink, boolean fromAnalysis,
                                 boolean isOriginDeleted, boolean syncFailed, String parentPageId) {
}
