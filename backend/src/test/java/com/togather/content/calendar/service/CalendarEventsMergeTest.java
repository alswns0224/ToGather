package com.togather.content.calendar.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.togather.auth.service.UserService;
import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.common.event.WorkspaceEventService;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.calendar.client.GoogleCalendarClient;
import com.togather.content.calendar.client.GoogleCalendarClient.CalendarEvent;
import com.togather.content.calendar.client.GoogleCalendarClient.EventList;
import com.togather.content.calendar.dto.CalendarEventResponse;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.ContentRefService.ContentRefUpsert;
import com.togather.integration.service.IntegrationService;
import com.togather.integration.service.IntegrationService.TargetAccess;
import com.togather.meeting.repository.MeetingRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/** 일정 화면: 팀 캘린더가 있어도 내 개인 일정을 함께 보여 준다. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CalendarEventsMergeTest {

    private static final Long WS = 3L;
    private static final Long USER = 20L;
    private static final String TEAM_CAL = "leader@example.com";
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Mock GoogleCalendarClient calendarClient;
    @Mock IntegrationService integrationService;
    @Mock ContentRefService contentRefService;
    @Mock UserService userService;
    @Mock MeetingRepository meetingRepository;
    @Mock WorkspaceEventService workspaceEventService;
    @Mock CalendarCopyService copyService;
    @Mock com.togather.workspace.repository.WorkspaceRepository workspaceRepository;
    @InjectMocks CalendarContentService service;

    private final AtomicLong refIds = new AtomicLong(100);

    @BeforeEach
    void setUp() {
        when(contentRefService.upsert(any(ContentRefUpsert.class))).thenAnswer(inv -> {
            ContentRefUpsert c = inv.getArgument(0);
            return new ContentRefDTO(refIds.incrementAndGet(), Provider.GOOGLE_CALENDAR, ContentType.EVENT,
                    c.originId(), c.title(), null, null, null, null, 0, false);
        });
        when(meetingRepository.findAllByCalendarRefIdIn(anyList())).thenReturn(List.of());
    }

    private static CalendarEvent event(String id, String title, int day) {
        LocalDateTime start = LocalDateTime.of(2026, 11, day, 10, 0);
        return new CalendarEvent(id, title, null, start, start.plusHours(1), false, List.of(), null, null, null);
    }

    /** ToGather가 이 워크스페이스(WS)에서 만든 일정 */
    private static CalendarEvent teamEvent(String id, String title, int day) {
        return tagged(id, title, day, String.valueOf(WS));
    }

    private static CalendarEvent tagged(String id, String title, int day, String workspaceTag) {
        LocalDateTime start = LocalDateTime.of(2026, 11, day, 10, 0);
        return new CalendarEvent(id, title, null, start, start.plusHours(1), false, List.of(), null, null, null, null,
                workspaceTag);
    }

    @Test
    void 팀장_캘린더의_다른_워크스페이스_일정과_표시_없는_일정은_팀_일정으로_주지_않는다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.empty());
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(
                teamEvent("t1", "우리 팀 회의", 5), tagged("o1", "다른 팀 리허설", 2, "99"), event("x1", "팀장 치과", 3)),
                List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title).containsExactly("우리 팀 회의");
    }

    @Test
    void 표시_없는_예전_일정은_이_워크스페이스에만_팀_일정으로_저장돼_있으면_팀_일정으로_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.empty());
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(
                event("old-ours", "예전 우리 회의", 4), event("old-shared", "여러 팀에 저장된 일정", 6)), List.of()));
        when(contentRefService.teamOriginsOnlyIn(eq(WS), eq(Provider.GOOGLE_CALENDAR), anyList()))
                .thenReturn(java.util.Set.of("old-ours"));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title).containsExactly("예전 우리 회의");
    }

    @Test
    void 팀장이_보면_팀_일정이_아닌_자기_캘린더_일정은_개인_일정으로_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.of("my-token"));
        List<CalendarEvent> leaderCalendar = List.of(teamEvent("t1", "우리 팀 회의", 5), tagged("o1", "다른 팀 리허설", 2, "99"));
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO))
                .thenReturn(new EventList(leaderCalendar, List.of()));
        when(calendarClient.listEventsWithDeleted("my-token", "primary", FROM, TO))
                .thenReturn(new EventList(leaderCalendar, List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title, CalendarEventResponse::personal)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("다른 팀 리허설", true),
                        org.assertj.core.groups.Tuple.tuple("우리 팀 회의", false));
    }

    @Test
    void 다른_워크스페이스의_팀_일정이_내_캘린더에_있으면_그_워크스페이스_이름을_알려_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.of("my-token"));
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO))
                .thenReturn(new EventList(List.of(teamEvent("t1", "우리 팀 회의", 5)), List.of()));
        // tagged: 그 팀장 캘린더의 원본, invited: 초대받은 같은 ID, copy: ToGather가 넣은 사본, p1: 진짜 개인 일정
        when(calendarClient.listEventsWithDeleted("my-token", "primary", FROM, TO)).thenReturn(new EventList(List.of(
                tagged("tagged", "다른 팀 리허설", 2, "99"), event("invited", "다른 팀 회의", 3),
                event("copy", "다른 팀 점검", 4), event("p1", "치과", 6)), List.of()));
        when(contentRefService.teamWorkspacesByOrigin(eq(Provider.GOOGLE_CALENDAR), anyCollection()))
                .thenReturn(java.util.Map.of("invited", 99L));
        when(copyService.copySources(eq(USER), anyCollection())).thenReturn(java.util.Map.of("copy", 500L));
        when(contentRefService.workspaceIds(anyCollection())).thenReturn(java.util.Map.of(500L, 99L));
        com.togather.workspace.domain.Workspace other = org.mockito.Mockito.mock(com.togather.workspace.domain.Workspace.class);
        when(other.getWorkspaceId()).thenReturn(99L);
        when(other.getName()).thenReturn("캡스톤 다른 팀");
        when(workspaceRepository.findAllById(anyCollection())).thenReturn(List.of(other));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title, CalendarEventResponse::otherWorkspaceName)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("다른 팀 리허설", "캡스톤 다른 팀"),
                        org.assertj.core.groups.Tuple.tuple("다른 팀 회의", "캡스톤 다른 팀"),
                        org.assertj.core.groups.Tuple.tuple("다른 팀 점검", "캡스톤 다른 팀"),
                        org.assertj.core.groups.Tuple.tuple("우리 팀 회의", null),
                        org.assertj.core.groups.Tuple.tuple("치과", null));
    }

    @Test
    void 다른_워크스페이스의_팀_일정은_여기서_삭제하지_못하고_그_이름을_알려_준다() {
        when(contentRefService.getOwner(700L)).thenReturn(new ContentRefService.ContentOwner(WS, USER, false));
        when(contentRefService.getContentRef(700L)).thenReturn(new ContentRefDTO(700L, Provider.GOOGLE_CALENDAR,
                ContentType.EVENT, "invited", "다른 팀 회의", null, null, null, null, 0, false));
        when(integrationService.getAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn("my-token");
        when(contentRefService.teamWorkspacesByOrigin(eq(Provider.GOOGLE_CALENDAR), anyCollection()))
                .thenReturn(java.util.Map.of("invited", 99L));
        com.togather.workspace.domain.Workspace other = org.mockito.Mockito.mock(com.togather.workspace.domain.Workspace.class);
        when(other.getName()).thenReturn("캡스톤 다른 팀");
        when(workspaceRepository.findById(99L)).thenReturn(Optional.of(other));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deleteEvent(WS, USER, 700L))
                .isInstanceOfSatisfying(com.togather.common.exception.BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(com.togather.common.exception.ErrorCode.CALENDAR_OTHER_WORKSPACE_EVENT);
                    assertThat(e.getMessage()).contains("캡스톤 다른 팀");
                });
        verify(calendarClient, never()).deleteEvent(any(), any(), any());
    }

    private void teamCalendar() {
        when(integrationService.findTargetAccess(WS, Provider.GOOGLE_CALENDAR))
                .thenReturn(Optional.of(new TargetAccess(1L, 10L, "team-token", List.of(TEAM_CAL))));
    }

    @Test
    void 팀_캘린더가_있으면_팀_일정과_내_개인_일정을_함께_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.of("my-token"));
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(teamEvent("t1", "팀 회의", 5)), List.of()));
        when(calendarClient.listEventsWithDeleted("my-token", "primary", FROM, TO)).thenReturn(new EventList(List.of(event("p1", "치과", 3)), List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title).containsExactly("치과", "팀 회의");
        assertThat(events).extracting(CalendarEventResponse::personal).containsExactly(true, false);
    }

    @Test
    void 두_캘린더에_같은_일정이_있으면_팀_일정으로_한_번만_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.of("my-token"));
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(teamEvent("t1", "팀 회의", 5)), List.of()));
        when(calendarClient.listEventsWithDeleted("my-token", "primary", FROM, TO))
                .thenReturn(new EventList(List.of(event("t1", "팀 회의", 5), event("p1", "치과", 3)), List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).hasSize(2);
        assertThat(events).filteredOn(e -> e.title().equals("팀 회의")).singleElement()
                .extracting(CalendarEventResponse::personal).isEqualTo(false);
    }

    @Test
    void 참여자_캘린더에_넣은_사본은_iCalUID가_같으므로_팀_일정으로_한_번만_준다() {
        teamCalendar();
        LocalDateTime start = LocalDateTime.of(2026, 11, 5, 10, 0);
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.of("my-token"));
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(
                new CalendarEvent("t1", "팀 회의", null, start, start.plusHours(1), false, List.of(), null, null, null,
                        "uid-1", "3")), List.of()));
        when(calendarClient.listEventsWithDeleted("my-token", "primary", FROM, TO)).thenReturn(new EventList(List.of(
                new CalendarEvent("copy-1", "팀 회의", null, start, start.plusHours(1), false, List.of(), null, null,
                        null, "uid-1")), List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).singleElement().extracting(CalendarEventResponse::personal).isEqualTo(false);
    }

    @Test
    void 개인_캘린더를_연동하지_않았으면_팀_일정만_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.empty());
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(teamEvent("t1", "팀 회의", 5)), List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title).containsExactly("팀 회의");
        verify(calendarClient, never()).listEventsWithDeleted(eq("my-token"), eq("primary"), any(), any());
    }

    @Test
    void 개인_캘린더를_읽지_못해도_팀_일정은_보여_준다() {
        teamCalendar();
        when(integrationService.findAccessToken(WS, USER, Provider.GOOGLE_CALENDAR))
                .thenThrow(new BusinessException(ErrorCode.EXTERNAL_API_ERROR));
        when(calendarClient.listEventsWithDeleted("team-token", TEAM_CAL, FROM, TO)).thenReturn(new EventList(List.of(teamEvent("t1", "팀 회의", 5)), List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::title).containsExactly("팀 회의");
    }

    @Test
    void 팀_캘린더가_없으면_내_개인_일정만_준다() {
        when(integrationService.findTargetAccess(WS, Provider.GOOGLE_CALENDAR)).thenReturn(Optional.empty());
        when(integrationService.getAccessToken(WS, USER, Provider.GOOGLE_CALENDAR)).thenReturn("my-token");
        when(calendarClient.listEventsWithDeleted("my-token", "primary", FROM, TO)).thenReturn(new EventList(List.of(event("p1", "치과", 3)), List.of()));

        List<CalendarEventResponse> events = service.getEvents(WS, USER, FROM, TO);

        assertThat(events).extracting(CalendarEventResponse::personal).containsExactly(true);
    }
}
