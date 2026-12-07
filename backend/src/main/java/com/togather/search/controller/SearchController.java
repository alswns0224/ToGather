package com.togather.search.controller;

import com.togather.common.auth.LoginUser;
import com.togather.common.enums.Provider;
import com.togather.common.response.ApiResponse;
import com.togather.search.dto.SearchAnswerResponse;
import com.togather.search.dto.SearchResponse;
import com.togather.search.service.SearchAnswerService;
import com.togather.search.service.SearchScheduleService;
import com.togather.search.service.SearchService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** UI-12 통합 검색 */
@RestController
@RequiredArgsConstructor
public class SearchController {

    private final SearchService searchService;
    private final SearchAnswerService searchAnswerService;
    private final SearchScheduleService searchScheduleService;

    /** 예: GET /api/workspaces/1/search?q=발표 담당&providers=SLACK,NOTION&limit=20 */
    @GetMapping("/api/workspaces/{workspaceId}/search")
    public ApiResponse<SearchResponse> search(@LoginUser Long userId, @PathVariable Long workspaceId,
                                              @RequestParam String q,
                                              @RequestParam(required = false) List<Provider> providers,
                                              @RequestParam(defaultValue = "20") int limit) {
        SearchResponse result = searchService.search(workspaceId, userId, q, providers, limit);
        // 날짜를 묻는 검색이면 그 기간의 일정을 함께 준다. ("12월 초에 무슨 일정 있었지?")
        return ApiResponse.ok(searchScheduleService.find(workspaceId, userId, result.query(), providers)
                .map(result::withSchedule).orElse(result));
    }

    /** 검색 결과 상위 자료로 AI가 짧게 답한다. 사용자가 "AI 답변 보기"를 눌렀을 때만 부른다. */
    @PostMapping("/api/workspaces/{workspaceId}/search/answer")
    public ApiResponse<SearchAnswerResponse> answer(@LoginUser Long userId, @PathVariable Long workspaceId,
                                                    @RequestBody AnswerRequest request) {
        return ApiResponse.ok(searchAnswerService.answer(workspaceId, userId, request.q(), request.providers()));
    }

    public record AnswerRequest(String q, List<Provider> providers) {
    }
}
