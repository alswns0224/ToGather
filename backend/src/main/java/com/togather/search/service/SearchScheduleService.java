package com.togather.search.service;

import com.togather.common.enums.Provider;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.calendar.dto.CalendarEventResponse;
import com.togather.content.calendar.service.CalendarContentService;
import com.togather.search.dto.SearchResponse.Event;
import com.togather.search.dto.SearchResponse.Schedule;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 날짜를 묻는 검색("12월 초에 무슨 일정 있었지?")에 그 기간의 일정을 함께 준다.
 * 일정은 통합 검색 색인에 없고, 임베딩은 날짜 범위를 이해하지 못하므로 따로 읽는다.
 * 일정 화면과 같은 범위(팀 일정 + 내 개인 일정)를 같은 권한으로 읽는다. 날짜 표현이 없으면 캘린더를 읽지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SearchScheduleService {

    static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    /** 한 번에 보여 줄 일정 수 (한 달이면 많을 수 있다) */
    static final int MAX_EVENTS = 30;
    private static final DateTimeFormatter LINE = DateTimeFormatter.ofPattern("M/d(E) HH:mm", Locale.KOREAN);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("M/d(E)", Locale.KOREAN);

    private final CalendarContentService calendarContentService;

    /**
     * @param providers 출처를 Slack·Notion·Drive 중 일부로 좁혔으면 일정은 찾지 않는다. ("전체"일 때만)
     */
    public Optional<Schedule> find(Long workspaceId, Long userId, String query, Collection<Provider> providers) {
        if (providers != null && !providers.isEmpty() && !providers.containsAll(SearchService.SEARCHABLE)) {
            return Optional.empty();
        }
        Optional<DateExpression.Range> range = DateExpression.parse(query, LocalDate.now(ZONE));
        if (range.isEmpty()) {
            return Optional.empty();
        }
        DateExpression.Range r = range.get();
        try {
            List<Event> events = calendarContentService.getEvents(workspaceId, userId, r.from().atStartOfDay(),
                            r.to().plusDays(1).atStartOfDay()).stream()
                    .limit(MAX_EVENTS)
                    .map(SearchScheduleService::toEvent)
                    .toList();
            return Optional.of(new Schedule(r.describe(), r.from(), r.to(), events, null));
        } catch (BusinessException e) {
            log.info("검색 일정 읽기 실패: workspaceId={}, userId={}, code={}", workspaceId, userId, e.getErrorCode());
            String notice = e.getErrorCode() == ErrorCode.CONNECTION_NOT_FOUND
                    ? "Google Calendar가 연동되지 않아 일정을 볼 수 없어요."
                    : "일정을 읽지 못했어요. 일정 화면에서 확인해 주세요.";
            return Optional.of(new Schedule(r.describe(), r.from(), r.to(), List.of(), notice));
        } catch (RuntimeException e) {
            log.warn("검색 일정 읽기 실패: workspaceId={}, userId={}, error={}", workspaceId, userId,
                    e.getClass().getSimpleName());
            return Optional.of(new Schedule(r.describe(), r.from(), r.to(), List.of(),
                    "일정을 읽지 못했어요. 일정 화면에서 확인해 주세요."));
        }
    }

    /** AI 답변에 넘길 일정 자료. 일정이 없으면 "일정 없음"도 근거가 된다. */
    public static String describe(Schedule schedule) {
        StringBuilder sb = new StringBuilder("(일정 · ").append(schedule.label()).append(")\n");
        if (schedule.notice() != null) {
            return sb.append(schedule.notice()).toString();
        }
        if (schedule.events().isEmpty()) {
            return sb.append("이 기간에 등록된 일정이 없음").toString();
        }
        for (Event e : schedule.events()) {
            sb.append("- ").append(e.allDay() || e.startAt() == null
                            ? (e.startAt() == null ? "" : DAY.format(e.startAt()) + " 종일")
                            : LINE.format(e.startAt()) + (e.endAt() == null ? "" : "~" + e.endAt().toLocalTime()))
                    .append(' ').append(e.title() == null ? "(제목 없음)" : e.title())
                    .append(e.personal() ? " [내 개인 일정]" : " [팀 일정]")
                    .append(e.meetingId() != null ? " [회의]" : "")
                    .append('\n');
        }
        return sb.toString().strip();
    }

    private static Event toEvent(CalendarEventResponse e) {
        return new Event(e.contentRefId(), e.title(), e.startAt(), e.endAt(), e.allDay(), e.personal(), e.meetingId());
    }
}
