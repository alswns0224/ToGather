package com.togather.content.calendar.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 일정 응답 (UI-07)
 *
 * @param meetingId 확정된 회의 일정이면 회의 ID (일반 일정과 구분 표시)
 * @param personal  팀 캘린더가 아니라 내 기본 캘린더의 일정인지
 * @param otherWorkspaceName 내 캘린더에 들어온 다른 워크스페이스의 팀 일정이면 그 워크스페이스 이름
 *                           (여기서는 고치거나 삭제할 수 없다). 아니면 null
 */
public record CalendarEventResponse(
        Long contentRefId,
        String title,
        LocalDateTime startAt,
        LocalDateTime endAt,
        boolean allDay,
        String description,
        List<String> attendees,
        String deepLink,
        String meetLink,
        Long meetingId,
        boolean personal,
        String otherWorkspaceName
) {

    public CalendarEventResponse(Long contentRefId, String title, LocalDateTime startAt, LocalDateTime endAt,
                                 boolean allDay, String description, List<String> attendees, String deepLink,
                                 String meetLink, Long meetingId, boolean personal) {
        this(contentRefId, title, startAt, endAt, allDay, description, attendees, deepLink, meetLink, meetingId,
                personal, null);
    }
}
