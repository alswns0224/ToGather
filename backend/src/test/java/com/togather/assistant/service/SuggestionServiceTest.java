package com.togather.assistant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.togather.assistant.dto.DetectResultResponse;
import com.togather.assistant.dto.MyTodoListDTO;
import com.togather.assistant.dto.SuggestionDTO;
import com.togather.assistant.dto.SuggestionUpdateRequest;
import com.togather.assistant.service.SuggestionService.AiCandidate;
import com.togather.assistant.service.SuggestionService.AiResult;
import com.togather.analysis.service.AnalysisService;
import com.togather.common.ai.GeminiClient;
import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.common.enums.SuggestionType;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.calendar.service.CalendarContentService;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.gmail.service.GmailContentService;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.ContentRefService.ContentRefUpsert;
import com.togather.content.slack.client.SlackApiClient;
import com.togather.content.slack.client.SlackApiClient.SlackUser;
import com.togather.integration.service.IntegrationService;
import com.togather.support.IntegrationTestSupport;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

class SuggestionServiceTest extends IntegrationTestSupport {

    @MockitoBean
    private GeminiClient geminiClient;
    @MockitoBean
    private SlackApiClient slackApiClient;
    @MockitoBean
    private IntegrationService integrationService;
    @MockitoBean
    private CalendarContentService calendarContentService;
    @MockitoBean
    private GmailContentService gmailContentService;
    @MockitoBean
    private AnalysisService analysisService;

    @Autowired
    private SuggestionService suggestionService;
    @Autowired
    private com.togather.meeting.service.MeetingService meetingService;
    @Autowired
    private ContentRefService contentRefService;

    private Long userId;
    private Long otherId;
    private Long workspaceId;
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        userId = createUser("철준", "cj@test.com");
        otherId = createUser("민준", "mj@test.com");
        workspaceId = createWorkspace(userId);
        addMember(workspaceId, otherId, "MEMBER");
        now = LocalDateTime.now(SlackApiClient.ZONE).withNano(0);
        when(integrationService.findAccessToken(eq(workspaceId), any(), eq(Provider.SLACK)))
                .thenReturn(Optional.of("token"));
        when(slackApiClient.findUserByEmail("token", "cj@test.com")).thenReturn(new SlackUser("U1", "철준", "cj@test.com"));
        when(slackApiClient.findUserByEmail("token", "mj@test.com")).thenReturn(new SlackUser("U2", "민준", "mj@test.com"));

        // 팀 채널 대화는 논의 정리에서 다루므로 AI 업무 보조는 보지 않는다. (내 멘션·내 메시지여도)
        save(Provider.SLACK, ContentType.MESSAGE, "C1:1", null, "U2", "민준", "<@U1> 채널에서 금요일 회식해요", now.minusHours(3));
        save(Provider.SLACK, ContentType.MESSAGE, "C1:2", null, "U1", "철준", "채널에서 제가 포스터 만들게요", now.minusHours(2));
        save(Provider.GMAIL, ContentType.MAIL, "mail-a", userId, null, "민준", "금요일 3시에 기획 회의해요", now.minusHours(2));
        save(Provider.GMAIL, ContentType.MAIL, "mail-b", userId, null, "조교", "발표 자료 초안 만들어 주세요", now.minusHours(3));
        save(Provider.GMAIL, ContentType.MAIL, "mail-1", userId, null, "교수님", "다음 주 중에 면담 가능할까요?", now.minusHours(4));
        save(Provider.GMAIL, ContentType.MAIL, "mail-2", otherId, null, "누군가", "민준의 메일", now.minusHours(4));
    }

    @Test
    void 본인_관련_메시지에서_후보를_찾고_같은_메시지는_다시_보지_않는다() {
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("SCHEDULE", "기획 회의", "s?", "2026-10-16T15:00", null),
                new AiCandidate("TASK", "발표 자료 초안 작성", "s2", null, "2026-10-15"),
                new AiCandidate("SCHEDULE", "교수님 면담", "s3", null, null))));

        DetectResultResponse result = suggestionService.detectCandidates(workspaceId, userId, null);

        assertThat(result.scannedMessages()).isEqualTo(3); // 내 메일 3개 (팀 채널 대화·남의 메일 제외)
        assertThat(result.created()).extracting(SuggestionDTO::title)
                .containsExactlyInAnyOrder("발표 자료 초안 작성", "교수님 면담"); // 근거 번호가 틀린 후보는 버림
        SuggestionDTO meeting = result.created().stream().filter(s -> s.title().equals("교수님 면담")).findFirst()
                .orElseThrow();
        assertThat(meeting.timeUndetermined()).isTrue();
        assertThat(meeting.sourceProvider()).isEqualTo(Provider.GMAIL);

        DetectResultResponse again = suggestionService.detectCandidates(workspaceId, userId, null);
        assertThat(again.scannedMessages()).isZero(); // 이미 Gemini에 보낸 메시지는 다시 보내지 않는다
    }

    @Test
    void 후보를_찾기_전에_내_Gmail을_동기화한다() {
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of()));

        suggestionService.detectCandidates(workspaceId, userId, null);

        verify(gmailContentService).syncNow(workspaceId, userId);
    }

    @Test
    void Gmail_동기화가_실패해도_저장된_메일로_후보를_찾는다() {
        org.mockito.Mockito.doThrow(new BusinessException(ErrorCode.REAUTH_REQUIRED))
                .when(gmailContentService).syncNow(workspaceId, userId);
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("TASK", "발표 자료 초안 작성", "s2", null, null))));

        assertThat(suggestionService.detectCandidates(workspaceId, userId, null).created()).hasSize(1);
    }

    @Test
    void 메일에서_찾은_후보는_승인하기_전에는_캘린더나_할_일에_등록하지_않는다() {
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("SCHEDULE", "교수님 면담", "s3", "2026-11-20T15:00", null),
                new AiCandidate("TASK", "면담 자료 준비", "s3", null, "2026-11-19"))));

        DetectResultResponse result = suggestionService.detectCandidates(workspaceId, userId, null);

        assertThat(result.created()).extracting(SuggestionDTO::sourceProvider).containsOnly(Provider.GMAIL);
        assertThat(result.created()).extracting(s -> s.status().name()).containsOnly("PENDING");
        verify(calendarContentService, never()).createPersonalEvent(any(), any(), any());
        assertThat(suggestionService.getMyTodoList(workspaceId, userId).personalTasks()).isEmpty();
        assertThat(suggestionService.getSuggestions(workspaceId, userId, null)).hasSize(2); // 검토 목록에만 있다
    }

    @Test
    void 이미_있는_할_일과_같은_후보는_제외한다() {
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("TASK", "발표 자료 초안 작성", "s2", null, null))));
        SuggestionDTO first = suggestionService.detectCandidates(workspaceId, userId, null).created().getFirst();
        suggestionService.approveTask(workspaceId, userId, first.suggestionId());

        save(Provider.GMAIL, ContentType.MAIL, "mail-c", userId, null, "조교", "발표 자료 초안 작성 다시 확인", now);
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("TASK", "발표 자료 초안 작성!", "s1", null, null))));

        assertThat(suggestionService.detectCandidates(workspaceId, userId, null).created()).isEmpty();
        MyTodoListDTO todos = suggestionService.getMyTodoList(workspaceId, userId);
        assertThat(todos.personalTasks()).extracting(t -> t.title()).containsExactly("발표 자료 초안 작성");
    }

    @Test
    void 시간이_미정인_일정은_일시를_정해야_승인할_수_있다() {
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("SCHEDULE", "교수님 면담", "s3", null, null))));
        SuggestionDTO suggestion = suggestionService.detectCandidates(workspaceId, userId, SuggestionType.SCHEDULE)
                .created().getFirst();

        assertThatThrownBy(() -> suggestionService.approveSchedule(workspaceId, userId, suggestion.suggestionId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SUGGESTION_TIME_REQUIRED));
        verify(calendarContentService, never()).createPersonalEvent(any(), any(), any());

        LocalDateTime at = LocalDateTime.of(2026, 10, 20, 14, 0);
        suggestionService.updateSuggestion(workspaceId, userId, suggestion.suggestionId(),
                new SuggestionUpdateRequest("교수님 면담", at, null));
        when(calendarContentService.createPersonalEvent(eq(workspaceId), eq(userId), any())).thenReturn(
                new ContentRefDTO(5L, Provider.GOOGLE_CALENDAR, ContentType.EVENT, "e", "교수님 면담", null, null, null,
                        null, 0, false));

        assertThat(suggestionService.approveSchedule(workspaceId, userId, suggestion.suggestionId())).isEqualTo(5L);
        assertThat(suggestionService.getSuggestions(workspaceId, userId, null)).isEmpty();
    }

    @Test
    void 다른_사람의_후보는_볼_수도_고칠_수도_없다() {
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of(
                new AiCandidate("TASK", "발표 자료 초안 작성", "s2", null, LocalDate.now().toString()))));
        SuggestionDTO mine = suggestionService.detectCandidates(workspaceId, userId, null).created().getFirst();

        assertThat(suggestionService.getSuggestions(workspaceId, otherId, null)).isEmpty();
        assertThatThrownBy(() -> suggestionService.dismissSuggestion(workspaceId, otherId, mine.suggestionId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SUGGESTION_NOT_FOUND));

        suggestionService.dismissSuggestion(workspaceId, userId, mine.suggestionId());
        assertThat(suggestionService.getSuggestions(workspaceId, userId, SuggestionType.TASK)).isEmpty();
    }

    @Test
    void 개인_할_일을_직접_추가하고_완료했다가_되돌리고_삭제한다() {
        var task = suggestionService.createPersonalTask(userId, " 회의록 정리 ", LocalDate.of(2026, 10, 20));
        assertThat(task.title()).isEqualTo("회의록 정리");

        suggestionService.completePersonalTask(userId, task.personalTaskId());
        assertThat(suggestionService.getMyTodoList(workspaceId, userId).personalTasks())
                .extracting(t -> t.status().name()).containsExactly("DONE"); // 완료한 것도 잠깐 보여준다

        suggestionService.reopenPersonalTask(userId, task.personalTaskId());
        suggestionService.updatePersonalTask(userId, task.personalTaskId(), "회의록 공유", null);
        assertThat(suggestionService.getMyTodoList(workspaceId, userId).personalTasks())
                .extracting(t -> t.title() + ":" + t.status()).containsExactly("회의록 공유:TODO");

        assertThatThrownBy(() -> suggestionService.deletePersonalTask(otherId, task.personalTaskId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PERSONAL_TASK_NOT_FOUND));
        suggestionService.deletePersonalTask(userId, task.personalTaskId());
        assertThat(suggestionService.getMyTodoList(workspaceId, userId).personalTasks()).isEmpty();
    }

    @Test
    void 제목_유사도() {
        assertThat(SuggestionService.isSimilar(SuggestionService.normalize("발표 자료 작성"),
                SuggestionService.normalize("발표자료작성!"))).isTrue();
        assertThat(SuggestionService.isSimilar(SuggestionService.normalize("회의"),
                SuggestionService.normalize("회의록 공유"))).isFalse();
    }

    @Test
    void 팀_채널_대화는_보지_않는다() {
        ContentRefDTO root = save(Provider.SLACK, ContentType.MESSAGE, "T:root", null, "U2", "민준",
                "다음 주 화요일 3시에 리허설 하자", now.minusMinutes(30));
        saveReply("T:r1", root.contentRefId(), "U1", "철준", "좋아요", now.minusMinutes(20));
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of()));

        DetectResultResponse result = suggestionService.detectCandidates(workspaceId, userId, null);

        assertThat(result.scannedMessages()).isEqualTo(3); // 내 메일만
        verify(geminiClient, never()).generateJson(org.mockito.ArgumentMatchers.contains("리허설 하자"), eq(AiResult.class));
        verify(geminiClient, never()).generateJson(org.mockito.ArgumentMatchers.contains("채널에서"), eq(AiResult.class));
    }

    @Test
    void 예전에_팀_채널_대화에서_찾은_후보는_목록에_보이지_않는다() {
        Long channel = save(Provider.SLACK, ContentType.MESSAGE, "T:old", null, "U1", "철준", "시연 준비는 내가 맡을게",
                now.minusMinutes(30)).contentRefId();
        suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId, SuggestionType.TASK, channel,
                "시연 준비", null, null));

        assertThat(suggestionService.getSuggestions(workspaceId, userId, null)).isEmpty();
    }

    @Test
    void 메시지가_많으면_나눠서_AI에_보내고_일부가_실패해도_나머지_후보는_만든다() {
        for (int i = 0; i < 25; i++) {
            save(Provider.GMAIL, ContentType.MAIL, "many:" + i, userId, null, "누군가", "메모 " + i, now.minusMinutes(60 - i));
        }
        when(geminiClient.generateJson(anyString(), eq(AiResult.class)))
                .thenReturn(new AiResult(List.of(new AiCandidate("TASK", "보고서 정리", "s1", null, null))))
                .thenThrow(new BusinessException(ErrorCode.AI_CALL_FAILED));

        DetectResultResponse result = suggestionService.detectCandidates(workspaceId, userId, null);

        // 28개(내 메일 3 + 25) → 20개, 8개 두 묶음. 하나만 성공
        verify(geminiClient, org.mockito.Mockito.times(2)).generateJson(anyString(), eq(AiResult.class));
        assertThat(result.created()).extracting(SuggestionDTO::title).containsExactly("보고서 정리");
        assertThat(result.scannedMessages()).isLessThan(28);
        assertThat(result.warnings()).anyMatch(w -> w.contains("살펴보지 못했어요"));
    }

    @Test
    void 내가_보낸_메일에서는_후보를_찾지_않는다() {
        when(integrationService.findOwnExternalAccountId(workspaceId, userId, Provider.GMAIL))
                .thenReturn(Optional.of("CJ@test.com"));
        save(Provider.GMAIL, ContentType.MAIL, "sent-1", userId, null, "\"철준\" <cj@test.com>",
                "리허설은 화요일 3시입니다", now.minusHours(1));
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of()));

        DetectResultResponse result = suggestionService.detectCandidates(workspaceId, userId, null);

        assertThat(result.scannedMessages()).isEqualTo(3); // 받은 메일만
        verify(geminiClient, never()).generateJson(org.mockito.ArgumentMatchers.contains("리허설은 화요일"), eq(AiResult.class));
    }

    private ContentRefDTO saveReply(String originId, Long parentRefId, String author, String authorName, String text,
                                    LocalDateTime at) {
        return contentRefService.upsert(new ContentRefUpsert(workspaceId, null, Provider.SLACK, ContentType.MESSAGE,
                originId + ":" + workspaceId, "C1", parentRefId, "#general", text, null, at, at, author, authorName));
    }

    @Autowired
    private com.togather.assistant.repository.SuggestionRepository suggestionRepository;

    @Test
    void 한_명이_팀_작업으로_등록하면_다른_팀원에게_생긴_같은_후보는_내린다() {
        Long thirdId = createUser("찬서", "cs@test.com");
        addMember(workspaceId, thirdId, "MEMBER");
        Long source = save(Provider.SLACK, ContentType.MESSAGE, "C1:9", null, "U2", "민준", "발표 자료 누가 정리해요?",
                now.minusMinutes(30)).contentRefId();
        var mine = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId, SuggestionType.TASK,
                source, "발표 자료 정리", null, LocalDate.now()));
        var others = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(otherId,
                SuggestionType.TASK, source, "발표자료 정리!", null, null));
        // 같은 메시지에서 다른 할 일이 하나 더 나온 사람: 제목이 같은 것만 내린다.
        var thirdSame = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(thirdId,
                SuggestionType.TASK, source, "발표 자료 정리", null, null));
        var thirdOther = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(thirdId,
                SuggestionType.TASK, source, "포스터 인쇄", null, null));
        var otherSchedule = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(otherId,
                SuggestionType.SCHEDULE, source, "발표 리허설", now.plusDays(1), null));

        suggestionService.approveTeamTask(workspaceId, userId, mine.getSuggestionId(), userId);

        assertThat(status(others.getSuggestionId())).isEqualTo(com.togather.common.enums.SuggestionStatus.DISMISSED);
        assertThat(status(thirdSame.getSuggestionId())).isEqualTo(com.togather.common.enums.SuggestionStatus.DISMISSED);
        assertThat(status(thirdOther.getSuggestionId())).isEqualTo(com.togather.common.enums.SuggestionStatus.PENDING);
        assertThat(status(otherSchedule.getSuggestionId())).isEqualTo(com.togather.common.enums.SuggestionStatus.PENDING);
    }

    @Test
    void 회의로_등록하면_회의를_만들고_메시지의_시각으로_바로_확정한다() {
        Long source = save(Provider.GMAIL, ContentType.MAIL, "mail-meet", userId, null, "민준",
                "피드백 회의는 다음 주 수요일 오후 2시에 하기로 함", now.minusMinutes(30)).contentRefId();
        LocalDateTime at = now.plusDays(7).withHour(14).withMinute(0).withSecond(0);
        var mine = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId,
                SuggestionType.SCHEDULE, source, "피드백 회의", at, null));
        Long eventRef = save(Provider.GOOGLE_CALENDAR, ContentType.EVENT, "ev-meet", null, null, null, "피드백 회의",
                now).contentRefId();
        when(calendarContentService.createMeetingEvent(eq(workspaceId), eq(userId), eq("피드백 회의"), eq(at),
                eq(at.plusHours(1)), any(), any())).thenReturn(new com.togather.content.calendar.dto.CalendarEventResponse(
                eventRef, "피드백 회의", at, at.plusHours(1), false, null, List.of(), null, "https://meet.google.com/x", null,
                false));

        var approval = suggestionService.approveTeamMeeting(workspaceId, userId, mine.getSuggestionId(),
                List.of(userId, otherId), null);

        var meeting = meetingService.getMeeting(workspaceId, approval.meetingId(), userId);
        assertThat(meeting.status()).isEqualTo(com.togather.common.enums.MeetingStatus.CONFIRMED);
        assertThat(meeting.startAt()).isEqualTo(at);
        assertThat(meeting.durationMinutes()).isEqualTo(60);
        assertThat(approval.calendarRefId()).isEqualTo(eventRef);
        assertThat(status(mine.getSuggestionId())).isEqualTo(com.togather.common.enums.SuggestionStatus.APPROVED);
        verify(calendarContentService, never()).createContent(any(), any(), any());
    }

    @Test
    void 개인_캘린더에_등록하면_다른_팀원_후보는_그대로_둔다() {
        Long source = save(Provider.SLACK, ContentType.MESSAGE, "C1:10", null, "U2", "민준", "내일 3시 리허설",
                now.minusMinutes(30)).contentRefId();
        var mine = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId,
                SuggestionType.SCHEDULE, source, "리허설", now.plusDays(1), null));
        var others = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(otherId,
                SuggestionType.SCHEDULE, source, "리허설", now.plusDays(1), null));
        when(calendarContentService.createPersonalEvent(eq(workspaceId), eq(userId), any())).thenReturn(
                new ContentRefDTO(source, Provider.GOOGLE_CALENDAR, ContentType.EVENT, "e1", "리허설", null, null, null,
                        now, 0, false));

        suggestionService.approveSchedule(workspaceId, userId, mine.getSuggestionId(), null);

        assertThat(status(others.getSuggestionId())).isEqualTo(com.togather.common.enums.SuggestionStatus.PENDING);
    }

    @Test
    void 내가_보낸_DM에서_나온_후보는_보여_주지_않는다() {
        when(integrationService.findOwnExternalAccountId(workspaceId, userId, Provider.SLACK))
                .thenReturn(Optional.of("T1:U1"));
        Long mine = save(Provider.SLACK, ContentType.MESSAGE, "dm:mine", userId, "U1", "철준",
                "내일 오전 10시에 영상 같이 봐줘", now.minusMinutes(10)).contentRefId();
        Long theirs = save(Provider.SLACK, ContentType.MESSAGE, "dm:theirs", userId, "U2", "민준",
                "내일 오후 3시에 자료 봐줘", now.minusMinutes(5)).contentRefId();
        suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId, SuggestionType.SCHEDULE, mine,
                "영상 검토", now.plusDays(1), null));
        suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId, SuggestionType.SCHEDULE, theirs,
                "자료 검토", now.plusDays(1), null));

        assertThat(suggestionService.getSuggestions(workspaceId, userId, null))
                .extracting(SuggestionDTO::title).containsExactly("자료 검토");
    }

    private Long saveMail(Long workspace, String gmailId, String subject, String body, LocalDateTime at) {
        return contentRefService.upsert(new ContentRefUpsert(workspace, userId, Provider.GMAIL, ContentType.MAIL,
                gmailId, null, null, subject, body, null, at, at, null, "교수님")).contentRefId();
    }

    @Test
    void 다른_워크스페이스에서_나온_내_메일_후보도_보이고_여기서_처리할_수_있다() {
        Long other = createWorkspace(userId);
        Long mail = saveMail(other, "gm-1", "면담 안내", "다음 주 화요일 3시에 면담해요", now.minusHours(1));
        var candidate = suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId,
                SuggestionType.SCHEDULE, mail, "교수님 면담", now.plusDays(7), null));

        assertThat(suggestionService.getSuggestions(workspaceId, userId, null))
                .extracting(SuggestionDTO::title).contains("교수님 면담");
        suggestionService.dismissSuggestion(workspaceId, userId, candidate.getSuggestionId());
        assertThat(suggestionService.getSuggestions(other, userId, null))
                .extracting(SuggestionDTO::title).doesNotContain("교수님 면담"); // 한 곳에서 처리하면 모두에서 사라진다
    }

    @Test
    void 다른_워크스페이스에서_이미_후보를_만든_메일은_다시_AI에_보내지_않는다() {
        Long other = createWorkspace(userId);
        Long there = saveMail(other, "gm-2", "보고서 마감", "보고서는 금요일까지 내 주세요", now.minusHours(1));
        suggestionRepository.save(new com.togather.assistant.domain.Suggestion(userId, SuggestionType.TASK, there,
                "보고서 제출", null, null));
        saveMail(workspaceId, "gm-2", "보고서 마감", "보고서는 금요일까지 내 주세요", now.minusHours(1));
        when(geminiClient.generateJson(anyString(), eq(AiResult.class))).thenReturn(new AiResult(List.of()));

        suggestionService.detectCandidates(workspaceId, userId, null);

        verify(geminiClient, never()).generateJson(org.mockito.ArgumentMatchers.contains("보고서는 금요일까지"),
                eq(AiResult.class));
    }

    private com.togather.common.enums.SuggestionStatus status(Long suggestionId) {
        return suggestionRepository.findById(suggestionId).orElseThrow().getStatus();
    }

    private ContentRefDTO save(Provider provider, ContentType type, String originId, Long owner, String author,
                               String authorName, String text, LocalDateTime at) {
        return contentRefService.upsert(new ContentRefUpsert(workspaceId, owner, provider, type,
                originId + ":" + workspaceId, provider == Provider.SLACK ? "C1" : null, null,
                provider == Provider.SLACK ? "#general" : "메일 제목", text, null, at, at, author, authorName));
    }
}
