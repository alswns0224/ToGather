package com.togather.search.dto;

import java.util.List;

/**
 * 통합 검색 AI 답변 (검색 결과 상위 자료만 근거로 Gemini가 만든 짧은 답)
 *
 * @param found   자료로 답할 수 있었는지
 * @param answer  답변 문장
 * @param sources 답의 근거가 된 검색 결과 (목록에서 바로 열 수 있게 검색 결과와 같은 형식)
 */
public record SearchAnswerResponse(String query, boolean found, String answer, List<SearchResponse.Item> sources) {
}
