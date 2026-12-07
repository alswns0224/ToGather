package com.togather.search.dto;

import com.togather.common.enums.Provider;
import com.togather.task.dto.TaskSummary;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 통합 검색 결과 (UC-12-01, SD-12-01)
 *
 * @param pending  아직 검색에 반영되지 않은 콘텐츠 수 (색인 중이면 0보다 크다)
 * @param schedule 검색어에 날짜 표현("12월 초", "다음 주")이 있으면 그 기간의 일정. 없으면 null
 */
public record SearchResponse(String query, List<Item> items, long pending, Schedule schedule) {

    public SearchResponse(String query, List<Item> items, long pending) {
        this(query, items, pending, null);
    }

    public SearchResponse withSchedule(Schedule schedule) {
        return new SearchResponse(query, items, pending, schedule);
    }

    /**
     * 날짜 질문의 기간과 그 기간의 일정 (일정 화면과 같은 범위: 팀 일정 + 내 개인 일정)
     *
     * @param label  찾은 날짜 표현 ("12월 초 (12/1~12/10)")
     * @param notice 일정을 읽지 못했을 때 안내 (캘린더 미연동 등). 읽었으면 null
     */
    public record Schedule(String label, LocalDate from, LocalDate to, List<Event> events, String notice) {
    }

    /** @param personal 팀 일정이 아니라 내 개인 캘린더 일정인지 */
    public record Event(Long contentRefId, String title, LocalDateTime startAt, LocalDateTime endAt, boolean allDay,
                        boolean personal, Long meetingId) {
    }

    /**
     * @param score   관련도 (코사인 유사도, 0~1)
     * @param appPath ToGather 안에서 여는 경로 (/workspaces/{id} 뒤에 붙인다)
     * @param tasks   이 콘텐츠가 관련 자료·산출물로 연결된 Task
     */
    public record Item(Long contentRefId, Provider provider, String title, String snippet, String deepLink,
                       LocalDateTime createdAt, String authorName, double score, String appPath,
                       List<TaskSummary> tasks) {
    }
}
