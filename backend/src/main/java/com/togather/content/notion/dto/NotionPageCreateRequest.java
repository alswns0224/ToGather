package com.togather.content.notion.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * @param databaseId          만들 연동 대상(데이터베이스·페이지). 비우면 연동한 첫 번째 대상
 * @param parentContentRefId  이 문서 아래 하위 페이지로 만든다. (databaseId보다 우선)
 */
public record NotionPageCreateRequest(@NotBlank @Size(max = 200) String title, @Size(max = 20000) String body,
                                      String databaseId, Long parentContentRefId) {
}
