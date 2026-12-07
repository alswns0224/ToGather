package com.togather.content.calendar.service;

import com.togather.auth.dto.UserSummary;
import com.togather.auth.service.UserService;
import com.togather.common.domain.DateRange;
import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.common.event.WorkspaceEventService;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.calendar.client.GoogleCalendarClient;
import com.togather.content.calendar.client.GoogleCalendarClient.CalendarEvent;
import com.togather.content.calendar.client.GoogleCalendarClient.EventList;
import com.togather.content.calendar.client.GoogleCalendarClient.EventWrite;
import com.togather.content.calendar.dto.CalendarEventCreateRequest;
import com.togather.content.calendar.dto.CalendarEventRequest;
import com.togather.content.calendar.dto.CalendarEventResponse;
import com.togather.content.calendar.dto.CalendarEventUpdateRequest;
import com.togather.content.calendar.dto.PersonalEventRequest;
import com.togather.content.dto.ContentDetailDTO;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.ContentRefService.ContentOwner;
import com.togather.content.service.ContentRefService.ContentRefUpsert;
import com.togather.integration.service.IntegrationService;
import com.togather.meeting.domain.Meeting;
import com.togather.meeting.repository.MeetingRepository;
import com.togather.workspace.domain.Workspace;
import com.togather.workspace.repository.WorkspaceRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Google Calendar 일정 (UC-07-01 ~ 04).
 *
 * <p>회의 확정·가용 시간처럼 호출한 쪽이 캘린더 오류를 잡고 계속 진행하는 경우가 있으므로,
 * BusinessException이 나도 호출한 쪽 트랜잭션을 롤백 전용으로 만들지 않는다(noRollbackFor).</p>
 *
 * <ul>
 *   <li><b>팀 캘린더</b>: 연동 관리에서 캘린더를 대상으로 고른 연결이 있으면 그 캘린더를 쓴다.</li>
 *   <li>팀 캘린더가 없으면 요청한 사용자의 기본 캘린더(primary)를 쓴다.</li>
 *   <li>content_ref.channelId에 캘린더 ID, originId에 일정 ID를 저장한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, noRollbackFor = BusinessException.class)
public class CalendarContentService {

    private static final String PRIMARY = "primary";

    private final GoogleCalendarClient calendarClient;
    private final IntegrationService integrationService;
    private final ContentRefService contentRefService;
    private final UserService userService;
    private final MeetingRepository meetingRepository;
    private final WorkspaceEventService workspaceEventService;
    private final CalendarCopyService copyService;
    private final WorkspaceRepository workspaceRepository;

    /** 캘린더 접근 정보. ownerUserId가 있으면 개인 캘린더 */
    private record Access(String token, String calendarId, Long ownerUserId) {
    }

    // ===================== 화면용 (UI-07) =====================

    /**
     * 기간 안의 일정 (월·주 조회).
     * 팀 캘린더가 있으면 팀 일정과 요청자 기본 캘린더의 개인 일정을 함께 준다.
     * 같은 일정이 두 캘린더에 다 있으면(팀 캘린더가 내 캘린더이거나, 팀 일정에 초대된 경우) 팀 일정으로 한 번만 준다.
     * 개인 캘린더를 읽지 못하면(미연동·재인증 필요 등) 팀 일정만 준다. 팀 캘린더가 없으면 지금처럼 개인 일정만 준다.
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public List<CalendarEventResponse> getEvents(Long workspaceId, Long userId, LocalDateTime from, LocalDateTime to) {
        if (!from.isBefore(to)) {
            throw new BusinessException(ErrorCode.INVALID_TIME_RANGE);
        }
        Optional<IntegrationService.TargetAccess> teamTarget =
                integrationService.findTargetAccess(workspaceId, Provider.GOOGLE_CALENDAR);
        Optional<Access> team = teamTarget.map(t -> new Access(t.accessToken(), t.targetIds().get(0), null));
        if (team.isEmpty()) {
            Access personal = personalAccess(workspaceId, userId);
            try {
                return toResponses(workspaceId, personal,
                        readEvents(workspaceId, personal, from, to));
            } catch (BusinessException e) {
                if (e.getErrorCode() == ErrorCode.REAUTH_REQUIRED) {
                    integrationService.reportUnauthorized(workspaceId, userId, Provider.GOOGLE_CALENDAR);
                }
                throw e;
            }
        }
        List<CalendarEvent> teamEvents;
        try {
            teamEvents = readEvents(workspaceId, team.get(), from, to);
        } catch (BusinessException e) {
            if (e.getErrorCode() == ErrorCode.REAUTH_REQUIRED) {
                // 팀장 캘린더 권한이 끊겼다. 팀장 연결을 재인증 필요로 표시한다.
                integrationService.reportUnauthorized(teamTarget.get().connectionId());
            }
            throw e;
        }
        // 팀장 캘린더에는 다른 워크스페이스 일정과 팀장 개인 일정도 있다. 이 워크스페이스 일정만 팀 일정으로 본다.
        teamEvents = onlyThisWorkspace(workspaceId, teamEvents);
        // 참여자 캘린더에 넣은 사본은 일정 ID가 달라도 iCalUID가 같으므로 둘 다로 거른다.
        Set<String> teamEventIds = teamEvents.stream()
                .flatMap(e -> java.util.stream.Stream.of(e.id(), e.iCalUid()))
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        List<CalendarEventResponse> all = new ArrayList<>(toResponses(workspaceId, team.get(), teamEvents));
        all.addAll(personalEventsOrEmpty(workspaceId, userId, from, to, teamEventIds));
        all.sort(Comparator.comparing(CalendarEventResponse::startAt, Comparator.nullsLast(Comparator.naturalOrder())));
        return all;
    }

    /**
     * 팀장 캘린더의 일정 중 이 워크스페이스의 팀 일정만 남긴다.
     * ToGather가 만든 일정에는 워크스페이스 표시가 있다. 표시가 없는 예전 일정은 이 워크스페이스에만 팀 일정으로
     * 저장돼 있을 때만 남긴다. (여러 워크스페이스에 함께 저장돼 있으면 어디 것인지 알 수 없어 뺀다)
     * 빠진 일정은 팀장 화면에서 개인 일정으로 보인다.
     */
    private List<CalendarEvent> onlyThisWorkspace(Long workspaceId, List<CalendarEvent> events) {
        String tag = String.valueOf(workspaceId);
        Set<String> legacy = contentRefService.teamOriginsOnlyIn(workspaceId, Provider.GOOGLE_CALENDAR,
                events.stream().filter(e -> e.workspaceTag() == null).map(CalendarEvent::id).toList());
        return events.stream()
                .filter(e -> e.workspaceTag() == null ? legacy.contains(e.id()) : tag.equals(e.workspaceTag()))
                .toList();
    }

    private List<CalendarEvent> readEvents(Long workspaceId, Access access, LocalDateTime from, LocalDateTime to) {
        EventList list = calendarClient.listEventsWithDeleted(access.token(), access.calendarId(), from, to);
        markCancelledDeleted(workspaceId, access, list.cancelledIds());
        return list.events();
    }

    /** 읽어 온 일정을 저장하고 화면 응답으로 바꾼다. */
    private List<CalendarEventResponse> toResponses(Long workspaceId, Access access, List<CalendarEvent> events) {
        return toResponses(workspaceId, access, events, Map.of());
    }

    /** @param otherWorkspaces 다른 워크스페이스의 팀 일정: 일정 ID → 그 워크스페이스 이름 */
    private List<CalendarEventResponse> toResponses(Long workspaceId, Access access, List<CalendarEvent> events,
                                                    Map<String, String> otherWorkspaces) {
        List<ContentRefDTO> refs = events.stream().map(e -> save(workspaceId, access, e)).toList();
        Map<Long, Long> meetings = meetingIdsByCalendarRef(refs.stream().map(ContentRefDTO::contentRefId).toList());
        return IntStream.range(0, events.size())
                .mapToObj(i -> toResponse(refs.get(i).contentRefId(), events.get(i),
                        meetings.get(refs.get(i).contentRefId()), access.ownerUserId() != null,
                        otherWorkspaces.get(events.get(i).id())))
                .toList();
    }

    /**
     * 내 기본 캘린더의 일정 중 다른 워크스페이스의 팀 일정: 일정 ID → 그 워크스페이스 이름.
     * 그 워크스페이스 팀장 캘린더의 원본(워크스페이스 표시가 있거나 저장된 팀 일정과 같은 ID. 초대받은 일정도 같은 ID)이거나
     * ToGather가 내 캘린더에 넣은 사본이면 해당한다. 이런 일정은 여기서 개인 일정으로 보이지만 고치거나 지울 수 없다.
     */
    private Map<String, String> otherWorkspaceTeamEvents(Long workspaceId, Long userId, List<CalendarEvent> events) {
        if (events.isEmpty()) {
            return Map.of();
        }
        List<String> ids = events.stream().map(CalendarEvent::id).toList();
        Map<String, Long> owners = new HashMap<>();
        for (CalendarEvent e : events) {
            if (e.workspaceTag() != null && e.workspaceTag().chars().allMatch(Character::isDigit)
                    && !e.workspaceTag().isEmpty()) {
                owners.put(e.id(), Long.valueOf(e.workspaceTag()));
            }
        }
        owners.putAll(Map.copyOf(otherWorkspaceOwners(userId, ids, owners)));
        owners.values().removeIf(workspaceId::equals);
        if (owners.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = workspaceRepository.findAllById(Set.copyOf(owners.values())).stream()
                .collect(Collectors.toMap(Workspace::getWorkspaceId, Workspace::getName));
        Map<String, String> result = new HashMap<>();
        owners.forEach((eventId, owner) -> result.put(eventId, names.getOrDefault(owner, "다른 워크스페이스")));
        return result;
    }

    /** 일정 ID로 찾은 팀 일정의 워크스페이스: ToGather가 넣은 사본, 저장된 팀 일정과 같은 ID 순으로 본다. (known에 있으면 건너뜀) */
    private Map<String, Long> otherWorkspaceOwners(Long userId, List<String> ids, Map<String, Long> known) {
        Map<String, Long> owners = new HashMap<>();
        Map<String, Long> copies = copyService.copySources(userId, ids);
        Map<Long, Long> copyWorkspaces = contentRefService.workspaceIds(copies.values());
        copies.forEach((eventId, refId) -> {
            Long owner = copyWorkspaces.get(refId);
            if (owner != null && !known.containsKey(eventId)) {
                owners.putIfAbsent(eventId, owner);
            }
        });
        contentRefService.teamWorkspacesByOrigin(Provider.GOOGLE_CALENDAR, ids).forEach((eventId, owner) -> {
            if (!known.containsKey(eventId)) {
                owners.putIfAbsent(eventId, owner);
            }
        });
        return owners;
    }

    /** 개인 일정이 다른 워크스페이스의 팀 일정이면 고치거나 지우지 못하게 그 이름을 담아 알린다. */
    private void rejectOtherWorkspaceEvent(Long workspaceId, Long userId, Access access, String eventId) {
        if (access.ownerUserId() == null) {
            return;
        }
        Long owner = otherWorkspaceOwners(userId, List.of(eventId), Map.of()).get(eventId);
        if (owner == null || owner.equals(workspaceId)) {
            return;
        }
        String name = workspaceRepository.findById(owner).map(Workspace::getName).orElse("다른 워크스페이스");
        throw new BusinessException(ErrorCode.CALENDAR_OTHER_WORKSPACE_EVENT,
                "'" + name + "' 워크스페이스에 등록된 팀 일정이에요. 그 워크스페이스에서 고치거나 삭제해 주세요.");
    }

    /** 요청자 기본 캘린더의 개인 일정. 연동이 없거나 읽지 못하면 빈 목록 (팀 일정은 그대로 보여 준다). */
    private List<CalendarEventResponse> personalEventsOrEmpty(Long workspaceId, Long userId, LocalDateTime from,
                                                              LocalDateTime to, Set<String> teamEventIds) {
        try {
            return integrationService.findAccessToken(workspaceId, userId, Provider.GOOGLE_CALENDAR)
                    .map(token -> {
                        Access personal = new Access(token, PRIMARY, userId);
                        List<CalendarEvent> events = readEvents(workspaceId, personal, from, to).stream()
                                .filter(e -> !teamEventIds.contains(e.id())
                                        && (e.iCalUid() == null || !teamEventIds.contains(e.iCalUid())))
                                .toList();
                        return toResponses(workspaceId, personal, events,
                                otherWorkspaceTeamEvents(workspaceId, userId, events));
                    })
                    .orElse(List.of());
        } catch (BusinessException e) {
            log.warn("개인 캘린더 일정을 읽지 못해 팀 일정만 보여 줍니다: workspaceId={}, userId={}, code={}",
                    workspaceId, userId, e.getErrorCode());
            if (e.getErrorCode() == ErrorCode.REAUTH_REQUIRED) {
                // 외부에서 권한을 끊었으면 바로 재인증 필요로 표시한다. 일정 화면은 연동 상태를 보고 안내를 띄운다.
                integrationService.reportUnauthorized(workspaceId, userId, Provider.GOOGLE_CALENDAR);
            }
            return List.of();
        }
    }

    @Transactional(noRollbackFor = BusinessException.class) // 원본 삭제 표시는 예외가 나도 남긴다
    public CalendarEventResponse getEvent(Long workspaceId, Long userId, Long contentRefId) {
        Access access = refAccess(workspaceId, userId, contentRefId);
        CalendarEvent event = fetchOrMarkDeleted(access, contentRefId);
        String otherWorkspace = access.ownerUserId() == null ? null
                : otherWorkspaceTeamEvents(workspaceId, userId, List.of(event)).get(event.id());
        return toResponse(contentRefId, event, meetingIdsByCalendarRef(List.of(contentRefId)).get(contentRefId),
                access.ownerUserId() != null, otherWorkspace);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public CalendarEventResponse createEvent(Long workspaceId, Long userId, CalendarEventCreateRequest request) {
        validateRange(request.startAt(), request.endAt());
        if (request.isPersonal()) {
            return createPersonalInternal(workspaceId, userId, request.title(), request.description(),
                    request.startAt(), request.endAt());
        }
        return createInternal(workspaceId, userId, request.title(), request.startAt(), request.endAt(),
                request.participantIds(), request.description(), false);
    }

    /**
     * 내 기본 캘린더에만 넣는 개인 일정. 참석자를 넣지 않고 워크스페이스 표시도 하지 않아 팀 일정으로 보이지 않는다.
     * 개인 일정이므로 다른 팀원에게 알리지 않는다.
     */
    private CalendarEventResponse createPersonalInternal(Long workspaceId, Long userId, String title,
                                                         String description, LocalDateTime startAt,
                                                         LocalDateTime endAt) {
        Access access = personalAccess(workspaceId, userId);
        CalendarEvent event = calendarClient.insertEvent(access.token(), access.calendarId(),
                new EventWrite(title, description, startAt, endAt, null), false);
        ContentRefDTO ref = save(workspaceId, access, event);
        return toResponse(ref.contentRefId(), event, null, true);
    }

    @Transactional(noRollbackFor = BusinessException.class) // 원본 삭제 표시는 예외가 나도 남긴다
    public CalendarEventResponse updateEvent(Long workspaceId, Long userId, Long contentRefId,
                                             CalendarEventUpdateRequest request) {
        Access access = refAccess(workspaceId, userId, contentRefId);
        String eventId = contentRefService.getContentRef(contentRefId).externalId();
        rejectOtherWorkspaceEvent(workspaceId, userId, access, eventId);
        CalendarEvent current = fetchOrMarkDeleted(access, contentRefId);
        LocalDateTime start = request.startAt() != null ? request.startAt() : current.startAt();
        LocalDateTime end = request.endAt() != null ? request.endAt() : current.endAt();
        validateRange(start, end);
        CalendarEvent updated = calendarClient.patchEvent(access.token(), access.calendarId(), eventId,
                new EventWrite(request.title(), request.description(), request.startAt(), request.endAt(),
                        request.participantIds() == null ? null : emails(workspaceId, request.participantIds())));
        contentRefService.updateContent(contentRefId, updated.title(), updated.description());
        copyService.syncCopies(workspaceId, contentRefId, access.calendarId(), access.ownerUserId(), updated,
                request.participantIds());
        notifyChanged(workspaceId, access);
        return toResponse(contentRefId, updated, meetingIdsByCalendarRef(List.of(contentRefId)).get(contentRefId),
                access.ownerUserId() != null);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    public void deleteEvent(Long workspaceId, Long userId, Long contentRefId) {
        Access access = refAccess(workspaceId, userId, contentRefId);
        String eventId = contentRefService.getContentRef(contentRefId).externalId();
        rejectOtherWorkspaceEvent(workspaceId, userId, access, eventId);
        calendarClient.deleteEvent(access.token(), access.calendarId(), eventId);
        copyService.deleteCopies(workspaceId, contentRefId);
        contentRefService.markOriginDeleted(contentRefId);
        notifyChanged(workspaceId, access);
    }

    // ===================== 다른 파트·회의 제공 (docs/shared-interfaces.md) =====================

    /** 팀 캘린더에 일정을 등록한다. (논의 분석의 회의 제안 SD-08-05 등) */
    @Transactional(noRollbackFor = BusinessException.class)
    public ContentRefDTO createContent(Long workspaceId, Long userId, CalendarEventRequest request) {
        LocalDateTime end = request.endAt() != null ? request.endAt() : request.startAt().plusHours(1);
        validateRange(request.startAt(), end);
        CalendarEventResponse created = createInternal(workspaceId, userId, request.title(), request.startAt(), end,
                request.participants(), request.description(), false);
        return contentRefService.getContentRef(created.contentRefId());
    }

    /** 회의 확정 시 Google Meet 링크와 함께 팀 캘린더에 등록한다. */
    @Transactional(noRollbackFor = BusinessException.class)
    public CalendarEventResponse createMeetingEvent(Long workspaceId, Long userId, String title, LocalDateTime startAt,
                                                    LocalDateTime endAt, List<Long> participantIds, String description) {
        return createInternal(workspaceId, userId, title, startAt, endAt, participantIds, description, true);
    }

    /** 사용자 개인 기본 캘린더에 일정을 등록한다. (AI 업무 보조 일정 승인 SD-13-01) */
    @Transactional(noRollbackFor = BusinessException.class)
    public ContentRefDTO createPersonalEvent(Long workspaceId, Long userId, PersonalEventRequest request) {
        LocalDateTime end = request.endAt() != null ? request.endAt() : request.startAt().plusHours(1);
        validateRange(request.startAt(), end);
        Access access = personalAccess(workspaceId, userId);
        CalendarEvent event = calendarClient.insertEvent(access.token(), access.calendarId(),
                new EventWrite(request.title(), null, request.startAt(), end, null), false);
        return save(workspaceId, access, event);
    }

    /** 통합 검색·협업 맥락에서 쓰는 일정 상세. 원본이 지워졌으면 보관 사본을 준다. */
    @Transactional(noRollbackFor = BusinessException.class)
    public ContentDetailDTO getContentDetail(Long contentRefId) {
        ContentOwner owner = contentRefService.getOwner(contentRefId);
        ContentRefDTO ref = contentRefService.getContentRef(contentRefId);
        if (!owner.isOriginDeleted()) {
            try {
                Access access = owner.ownerUserId() != null
                        ? personalAccess(owner.workspaceId(), owner.ownerUserId())
                        : teamAccess(owner.workspaceId());
                CalendarEvent event = calendarClient.getEvent(access.token(), access.calendarId(), ref.externalId());
                return new ContentDetailDTO(contentRefId, Provider.GOOGLE_CALENDAR, event.title(), event.description(),
                        event.htmlLink(), null, event.startAt(), event.attendeeEmails(), event.description(), false);
            } catch (BusinessException e) {
                if (e.getErrorCode() != ErrorCode.CALENDAR_EVENT_NOT_FOUND) {
                    throw e;
                }
                contentRefService.markOriginDeleted(contentRefId);
            }
        }
        ContentRefDTO saved = contentRefService.getContentRef(contentRefId);
        return new ContentDetailDTO(contentRefId, Provider.GOOGLE_CALENDAR, saved.title(), saved.content(),
                saved.deepLink(), null, null, List.of(), saved.content(), true);
    }

    /**
     * 사용자 기본 캘린더에서 일정이 있는 시간대 (회의 가용 시간 자동 표시, 명세서 getContentsByUser).
     * 캘린더를 연동하지 않았으면 빈 목록.
     */
    public List<DateRange> getBusyTimes(Long workspaceId, Long userId, DateRange period) {
        return integrationService.findAccessToken(workspaceId, userId, Provider.GOOGLE_CALENDAR)
                .map(token -> calendarClient.getBusyTimes(token, period.getStart(), period.getEnd()))
                .orElse(List.of());
    }

    /** 사용자가 이 워크스페이스에서 Google Calendar를 연동했는지 */
    public boolean isCalendarConnected(Long workspaceId, Long userId) {
        return integrationService.hasConnection(workspaceId, userId, Provider.GOOGLE_CALENDAR);
    }

    // ===================== 내부 =====================

    private CalendarEventResponse createInternal(Long workspaceId, Long userId, String title, LocalDateTime startAt,
                                                 LocalDateTime endAt, List<Long> participantIds, String description,
                                                 boolean withMeet) {
        Access access = workspaceAccess(workspaceId, userId);
        CalendarEvent event = calendarClient.insertEvent(access.token(), access.calendarId(),
                new EventWrite(title, description, startAt, endAt, emails(workspaceId, participantIds), workspaceId), withMeet);
        ContentRefDTO ref = save(workspaceId, access, event);
        copyService.copyToParticipants(workspaceId, ref.contentRefId(), access.calendarId(), access.ownerUserId(),
                event, participantIds);
        notifyChanged(workspaceId, access);
        return toResponse(ref.contentRefId(), event, null, access.ownerUserId() != null);
    }

    /** 팀 캘린더를 바꾼 직후, 일정 화면을 보고 있는 다른 팀원에게 알린다. (커밋된 뒤 전송) 개인 캘린더는 알리지 않는다. */
    private void notifyChanged(Long workspaceId, Access access) {
        if (access.ownerUserId() == null) {
            workspaceEventService.publish(workspaceId, Provider.GOOGLE_CALENDAR.name(), access.calendarId());
        }
    }

    /** 팀 캘린더가 있으면 팀 캘린더, 없으면 요청자의 기본 캘린더 */
    private Access workspaceAccess(Long workspaceId, Long userId) {
        return integrationService.findTargetAccess(workspaceId, Provider.GOOGLE_CALENDAR)
                .map(t -> new Access(t.accessToken(), t.targetIds().get(0), null))
                .orElseGet(() -> personalAccess(workspaceId, userId));
    }

    private Access teamAccess(Long workspaceId) {
        return integrationService.findTargetAccess(workspaceId, Provider.GOOGLE_CALENDAR)
                .map(t -> new Access(t.accessToken(), t.targetIds().get(0), null))
                .orElseThrow(() -> new BusinessException(ErrorCode.CONNECTION_NOT_FOUND));
    }

    private Access personalAccess(Long workspaceId, Long userId) {
        return new Access(integrationService.getAccessToken(workspaceId, userId, Provider.GOOGLE_CALENDAR), PRIMARY, userId);
    }

    /** 저장된 일정의 접근 정보. 다른 워크스페이스나 다른 사람의 개인 일정이면 404 */
    private Access refAccess(Long workspaceId, Long userId, Long contentRefId) {
        ContentOwner owner = contentRefService.getOwner(contentRefId);
        ContentRefDTO ref = contentRefService.getContentRef(contentRefId);
        if (!owner.workspaceId().equals(workspaceId) || ref.provider() != Provider.GOOGLE_CALENDAR) {
            throw new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND);
        }
        if (owner.isOriginDeleted()) {
            throw new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND);
        }
        if (owner.ownerUserId() != null) {
            if (!owner.ownerUserId().equals(userId)) {
                throw new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND);
            }
            return personalAccess(workspaceId, userId);
        }
        String calendarId = contentRefService.getChannelId(contentRefId);
        if (calendarId == null || calendarId.isBlank()) {
            throw new BusinessException(ErrorCode.CALENDAR_EVENT_NOT_FOUND);
        }
        return integrationService.findTargetAccess(workspaceId, Provider.GOOGLE_CALENDAR, calendarId)
                .map(target -> new Access(target.accessToken(), calendarId, null))
                .orElseThrow(() -> new BusinessException(ErrorCode.CONNECTION_NOT_FOUND));
    }

    private CalendarEvent fetchOrMarkDeleted(Access access, Long contentRefId) {
        String eventId = contentRefService.getContentRef(contentRefId).externalId();
        try {
            return calendarClient.getEvent(access.token(), access.calendarId(), eventId);
        } catch (BusinessException e) {
            if (e.getErrorCode() == ErrorCode.CALENDAR_EVENT_NOT_FOUND) {
                contentRefService.markOriginDeleted(contentRefId);
            }
            throw e;
        }
    }

    /**
     * Google에서 지운 일정의 사본을 원본 삭제로 표시한다. (행은 남김: 회의·근거 연결 보존)
     * 같은 캘린더(팀/개인)의 사본만 표시한다.
     */
    private void markCancelledDeleted(Long workspaceId, Access access, List<String> cancelledIds) {
        for (String eventId : cancelledIds) {
            contentRefService.findByOrigin(workspaceId, Provider.GOOGLE_CALENDAR, eventId)
                    .filter(ref -> Objects.equals(contentRefService.getOwner(ref.contentRefId()).ownerUserId(),
                            access.ownerUserId()))
                    .ifPresent(ref -> contentRefService.markOriginDeleted(ref.contentRefId()));
        }
    }

    private ContentRefDTO save(Long workspaceId, Access access, CalendarEvent event) {
        return contentRefService.upsert(new ContentRefUpsert(workspaceId, access.ownerUserId(), Provider.GOOGLE_CALENDAR,
                ContentType.EVENT, event.id(), access.calendarId(), null, event.title(), event.description(),
                event.htmlLink(), event.createdAt() != null ? event.createdAt() : event.startAt()));
    }

    /**
     * 참석자 초대 이메일. 이 워크스페이스에서 Google Calendar를 연결했으면 그 계정 이메일로,
     * 연결하지 않았으면 로그인 이메일로 초대한다. (로그인 계정과 다른 계정의 캘린더를 연결한 경우 그 캘린더에 초대가 보이도록)
     */
    private List<String> emails(Long workspaceId, List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        return userService.getUsers(userIds).stream()
                .map(user -> integrationService.findOwnExternalAccountId(workspaceId, user.userId(),
                                Provider.GOOGLE_CALENDAR)
                        .filter(email -> email.contains("@"))
                        .orElse(user.email()))
                .distinct()
                .toList();
    }

    private Map<Long, Long> meetingIdsByCalendarRef(List<Long> contentRefIds) {
        if (contentRefIds.isEmpty()) {
            return Map.of();
        }
        return meetingRepository.findAllByCalendarRefIdIn(contentRefIds).stream()
                .collect(Collectors.toMap(Meeting::getCalendarRefId, Meeting::getMeetingId, (a, b) -> a));
    }

    private static CalendarEventResponse toResponse(Long contentRefId, CalendarEvent e, Long meetingId, boolean personal) {
        return toResponse(contentRefId, e, meetingId, personal, null);
    }

    private static CalendarEventResponse toResponse(Long contentRefId, CalendarEvent e, Long meetingId, boolean personal,
                                                    String otherWorkspaceName) {
        return new CalendarEventResponse(contentRefId, e.title(), e.startAt(), e.endAt(), e.allDay(), e.description(),
                e.attendeeEmails(), e.htmlLink(), e.meetLink(), meetingId, personal, otherWorkspaceName);
    }

    private static void validateRange(LocalDateTime start, LocalDateTime end) {
        if (start == null || end == null || !start.isBefore(end)) {
            throw new BusinessException(ErrorCode.INVALID_TIME_RANGE);
        }
    }
}
