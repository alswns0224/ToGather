package com.togather.content.slack.service;

import com.togather.common.enums.Provider;
import com.togather.common.event.WorkspaceEventService;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.common.response.PageResponse;
import com.togather.content.access.ContentAccessService;
import com.togather.content.domain.ContentRef;
import com.togather.content.dto.ContentDetailDTO;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.repository.ContentRefRepository;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.ContentRefService.ContentRefUpsert;
import com.togather.content.service.TeamTokenResolver;
import com.togather.content.slack.client.SlackApiClient;
import com.togather.content.slack.client.SlackApiClient.SlackFile;
import com.togather.content.slack.client.SlackApiClient.SlackMessage;
import com.togather.content.slack.client.SlackApiClient.SlackUser;
import com.togather.content.slack.domain.SlackFileDriveCopy;
import com.togather.content.slack.dto.SlackAttachmentResponse;
import com.togather.content.slack.dto.SlackChannelResponse;
import com.togather.content.slack.repository.SlackFileDriveCopyRepository;
import com.togather.content.slack.dto.SlackMessageResponse;
import com.togather.content.slack.dto.ThreadDetailResponse;
import com.togather.integration.service.IntegrationService;
import com.togather.sync.dto.SyncStatusResponse;
import com.togather.sync.service.SyncService;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * C-03-02 SlackContentService (UC-04-01). 화면은 동기화해 둔 content_ref를 먼저 보여준다. (README 성능 목표)
 * 외부 API를 부르는 메서드는 DB 트랜잭션 밖에서 실행한다. (NOT_SUPPORTED)
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class SlackContentService {

    /** AI 업무 보조가 보는 기간 */
    static final int USER_MESSAGE_DAYS = 14;
    private static final int RECENT_LIMIT = 200;

    private final ContentRefRepository contentRefRepository;
    private final ContentRefService contentRefService;
    private final IntegrationService integrationService;
    private final TeamTokenResolver teamTokenResolver;
    private final SlackApiClient slackApiClient;
    private final SlackDirectory slackDirectory;
    private final SlackSyncAdapter slackSyncAdapter;
    private final SyncService syncService;
    private final WorkspaceEventService workspaceEventService;
    private final ContentAccessService contentAccess;
    private final SlackFileDriveCopyRepository slackFileDriveCopyRepository;

    // ===================== 화면 (UI-04) =====================

    /** 연동 대상으로 선택한 채널 목록과 동기화 상태 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<SlackChannelResponse> getChannels(Long workspaceId, Long userId) {
        // 내 Slack 계정으로 연동해야 하고, 그 계정이 멤버인 채널만 보인다. (Slack 권한과 같게)
        contentAccess.requireOwnConnection(workspaceId, userId, Provider.SLACK);
        Set<String> visible = contentAccess.visibleTargets(workspaceId, userId, Provider.SLACK);
        List<String> channelIds = integrationService.getConnectionTargets(workspaceId, Provider.SLACK).stream()
                .filter(visible::contains).toList();
        Optional<String> token = findToken(workspaceId, userId);
        Map<String, SyncStatusResponse> statuses = syncService.getStatuses(workspaceId, Provider.SLACK).stream()
                .collect(Collectors.toMap(SyncStatusResponse::targetId, Function.identity(), (a, b) -> a));
        return channelIds.stream().map(channelId -> {
            String name = token.map(t -> slackDirectory.getChannelName(workspaceId, t, channelId))
                    .orElseGet(() -> slackDirectory.getCachedChannelName(workspaceId, channelId));
            SyncStatusResponse status = statuses.get(channelId);
            return new SlackChannelResponse(channelId, name, status == null ? null : status.lastSyncedAt(),
                    status != null && status.failed(), status == null ? null : status.lastError());
        }).toList();
    }

    /** 채널의 메시지 (최신순 페이지). 화면에서 시간순으로 뒤집어 표시한다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PageResponse<SlackMessageResponse> getChannelMessages(Long workspaceId, Long userId, String channelId,
                                                                 Pageable pageable) {
        checkLinkedChannel(workspaceId, channelId);
        contentAccess.requireTarget(workspaceId, userId, Provider.SLACK, channelId);
        // Slack에서 지운 메시지는 채널 화면에서 빼고, 분석 근거·Task 연결에서만 보관된 사본을 보여준다.
        // 단, 답글이 남아 있는 스레드의 root는 Slack처럼 "삭제된 메시지" 자리로 남겨 답글을 볼 수 있게 한다.
        Page<ContentRef> page = contentRefRepository.findChannelRoots(workspaceId, Provider.SLACK, channelId, pageable);
        Map<Long, Long> replyCounts = contentRefService.countReplies(
                page.getContent().stream().map(ContentRef::getContentRefId).toList());
        String mySlackId = findMySlackId(workspaceId, userId).orElse(null);
        return PageResponse.from(page, ref -> toResponse(ref,
                replyCounts.getOrDefault(ref.getContentRefId(), 0L).intValue(), mySlackId));
    }

    /**
     * 스레드 본문·답글·원본 링크. Slack에서 최신 답글을 가져와 저장한 뒤 보여주고,
     * Slack 호출이 실패하면 저장된 내용만 보여준다. (refreshFailed=true)
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ThreadDetailResponse getThreadDetail(Long workspaceId, Long userId, String channelId, String messageTs) {
        checkLinkedChannel(workspaceId, channelId);
        contentAccess.requireTarget(workspaceId, userId, Provider.SLACK, channelId);
        Long rootRefId = contentRefService.findByOrigin(workspaceId, Provider.SLACK,
                        SlackMessageFormat.originId(channelId, messageTs))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND)).contentRefId();
        boolean refreshFailed = false;
        if (!contentRefService.getOwner(rootRefId).isOriginDeleted()) {
            try {
                String token = teamTokenResolver.tokenFor(workspaceId, Provider.SLACK, channelId, userId);
                slackSyncAdapter.syncReplies(workspaceId, token, channelId,
                        slackDirectory.getChannelName(workspaceId, token, channelId), messageTs, rootRefId, null);
            } catch (BusinessException e) {
                log.info("스레드 새로고침 실패, 저장된 내용 표시: workspaceId={}, error={}", workspaceId, e.getErrorCode());
                refreshFailed = true;
            }
        }
        // 새로고침에서 원본 삭제로 바뀌었을 수 있으므로 새로고침이 끝난 뒤에 읽는다.
        ContentRef root = contentRefRepository.findById(rootRefId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        Set<Long> deleted = new HashSet<>(contentRefRepository.findDeletedReplyIds(rootRefId));
        List<ContentRef> replies = contentRefRepository.findAllByParentRefIdOrderByCreatedAtAsc(rootRefId)
                .stream().filter(r -> !deleted.contains(r.getContentRefId())).toList();
        String mySlackId = findMySlackId(workspaceId, userId).orElse(null);
        return new ThreadDetailResponse(toResponse(root, replies.size(), mySlackId),
                replies.stream().map(r -> toResponse(r, 0, mySlackId)).toList(), root.getDeepLink(), refreshFailed);
    }

    // ===================== 작성·수정·삭제 (UC-04-02 ~ 04) =====================

    /** 채널에 메시지를 작성하고 content_ref로 저장한다. 본인 Slack 연결이 있어야 본인 이름으로 보낼 수 있다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SlackMessageResponse createMessage(Long workspaceId, Long userId, String channelId, String body) {
        return post(workspaceId, userId, channelId, null, null, body);
    }

    /** 스레드에 답글을 작성한다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SlackMessageResponse createReply(Long workspaceId, Long userId, String channelId, String threadTs,
                                            String body) {
        ContentRef root = getMessage(workspaceId, channelId, threadTs);
        if (root.getParentRefId() != null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT); // 답글에는 답글을 달 수 없다.
        }
        return post(workspaceId, userId, channelId, threadTs, root.getContentRefId(), body);
    }

    /** 본인 메시지만 수정할 수 있다. 남의 메시지면 Slack이 거부한다. (SLACK_ACTION_FORBIDDEN) */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SlackMessageResponse updateMessage(Long workspaceId, Long userId, String channelId, String messageTs,
                                              String body) {
        validateInput(body);
        contentAccess.requireTarget(workspaceId, userId, Provider.SLACK, channelId);
        ContentRef ref = getMessage(workspaceId, channelId, messageTs);
        slackApiClient.updateMessage(ownToken(workspaceId, userId), channelId, messageTs, body);
        List<SlackFile> files = SlackMessageFormat.parse(ref.getContent()).attachments().stream()
                .map(a -> new SlackFile(a.name(), a.url(), null))
                .toList();
        contentRefService.upsert(new ContentRefUpsert(workspaceId, null, Provider.SLACK, ref.getContentType(),
                ref.getOriginId(), channelId, ref.getParentRefId(), ref.getTitle(),
                SlackMessageFormat.toContent(body, files), ref.getDeepLink(), ref.getCreatedAt(),
                LocalDateTime.now(SlackApiClient.ZONE), null, null));
        notifyChanged(workspaceId, channelId);
        return reload(ref.getContentRefId(), workspaceId, userId);
    }

    /** 이 메시지를 이미 저장했는지 (Slack 이벤트로 받은 새 메시지가 ToGather에서 쓴 것인지 확인) */
    public boolean isStored(Long workspaceId, String channelId, String ts) {
        return contentRefRepository.findByWorkspaceIdAndProviderAndOriginId(workspaceId, Provider.SLACK,
                SlackMessageFormat.originId(channelId, ts)).isPresent();
    }

    /** ToGather에서 작성·수정·삭제한 직후, 같은 채널을 보고 있는 다른 팀원 화면에 바로 알린다. */
    private void notifyChanged(Long workspaceId, String channelId) {
        workspaceEventService.publish(workspaceId, Provider.SLACK.name(), channelId);
    }

    // ===================== Slack 실시간 이벤트 (SlackEventService) =====================

    /**
     * Slack에서 수정된 메시지를 반영한다. 첨부 파일은 저장된 것을 유지한다.
     *
     * @return 저장된 메시지가 있어 반영했으면 true (없으면 동기화로 가져와야 함)
     */
    @Transactional
    public boolean applyRemoteEdit(Long workspaceId, String channelId, String ts, String text, LocalDateTime editedAt) {
        return contentRefRepository.findByWorkspaceIdAndProviderAndOriginId(workspaceId, Provider.SLACK,
                        SlackMessageFormat.originId(channelId, ts))
                .map(ref -> {
                    List<SlackFile> files = SlackMessageFormat.parse(ref.getContent()).attachments().stream()
                            .map(att -> new SlackFile(att.name(), att.url(), null))
                            .toList();
                    contentRefService.upsert(new ContentRefUpsert(workspaceId, null, Provider.SLACK,
                            ref.getContentType(), ref.getOriginId(), channelId, ref.getParentRefId(), ref.getTitle(),
                            SlackMessageFormat.toContent(text, files), ref.getDeepLink(), ref.getCreatedAt(),
                            editedAt != null ? editedAt : LocalDateTime.now(SlackApiClient.ZONE), null, null));
                    return true;
                })
                .orElse(false);
    }

    /** Slack에서 삭제된 메시지를 원본 삭제로 표시한다. 저장된 적 없으면 아무것도 하지 않는다. */
    @Transactional
    public void applyRemoteDelete(Long workspaceId, String channelId, String ts) {
        contentRefRepository.findByWorkspaceIdAndProviderAndOriginId(workspaceId, Provider.SLACK,
                        SlackMessageFormat.originId(channelId, ts))
                .filter(ref -> !ref.isOriginDeleted())
                .ifPresent(ref -> contentRefService.markOriginDeleted(ref.getContentRefId()));
    }

    /** 본인 메시지만 삭제할 수 있다. content_ref는 지우지 않고 원본 삭제로 표시한다. (근거 발언·Task 연결 보존) */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean deleteMessage(Long workspaceId, Long userId, String channelId, String messageTs) {
        contentAccess.requireTarget(workspaceId, userId, Provider.SLACK, channelId);
        ContentRef ref = getMessage(workspaceId, channelId, messageTs);
        slackApiClient.deleteMessage(ownToken(workspaceId, userId), channelId, messageTs);
        contentRefService.markOriginDeleted(ref.getContentRefId());
        notifyChanged(workspaceId, channelId);
        return true;
    }

    private SlackMessageResponse post(Long workspaceId, Long userId, String channelId, String threadTs,
                                      Long rootRefId, String body) {
        contentAccess.requireTarget(workspaceId, userId, Provider.SLACK, channelId);
        validateInput(body);
        checkLinkedChannel(workspaceId, channelId);
        String token = ownToken(workspaceId, userId);
        SlackMessage posted = slackApiClient.postMessage(token, channelId, threadTs, body);
        Map<String, SlackUser> users = posted.userId() == null ? Map.of()
                : slackDirectory.getUsers(workspaceId, token, List.of(posted.userId()));
        ContentRefDTO saved = slackSyncAdapter.save(workspaceId, token, channelId,
                slackDirectory.getChannelName(workspaceId, token, channelId), posted, rootRefId, users);
        if (saved == null) {
            // Slack에는 전송됐으므로 다음 동기화에서 저장된다. 화면이 다시 보내지 않도록 성공으로 응답한다.
            log.warn("작성한 메시지 저장 실패, 다음 동기화에서 반영: workspaceId={}, channelId={}", workspaceId, channelId);
            return new SlackMessageResponse(null, channelId, posted.ts(), posted.userId(), null, body, List.of(),
                    posted.createdAt(), false, 0, null, false, true, true);
        }
        notifyChanged(workspaceId, channelId);
        return reload(saved.contentRefId(), workspaceId, userId);
    }

    private SlackMessageResponse reload(Long contentRefId, Long workspaceId, Long userId) {
        ContentRef ref = contentRefRepository.findById(contentRefId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return toResponse(ref, (int) contentRefRepository.countByParentRefIdAndIsOriginDeletedFalse(contentRefId),
                findMySlackId(workspaceId, userId).orElse(null));
    }

    private ContentRef getMessage(Long workspaceId, String channelId, String messageTs) {
        checkLinkedChannel(workspaceId, channelId);
        return contentRefRepository.findByWorkspaceIdAndProviderAndOriginId(workspaceId, Provider.SLACK,
                        SlackMessageFormat.originId(channelId, messageTs))
                .filter(ref -> !ref.isOriginDeleted())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    /** 팀원의 토큰으로 대신 보내지 않도록 본인 연결만 허용한다. */
    private String ownToken(Long workspaceId, Long userId) {
        if (!integrationService.hasConnection(workspaceId, userId, Provider.SLACK)) {
            throw new BusinessException(ErrorCode.SLACK_OWN_CONNECTION_REQUIRED);
        }
        return integrationService.getAccessToken(workspaceId, userId, Provider.SLACK);
    }

    /** 명세서 validateInput: 빈 본문, 4,000자 초과 거부 */
    private static void validateInput(String body) {
        if (body == null || body.isBlank() || body.length() > 4000) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
    }

    // ===================== 다른 파트 제공 (docs/shared-interfaces.md) =====================

    /** 워크스페이스의 Slack 대화(스레드 root) 최근 200개 (Task 관련 자료 후보) */
    public List<ContentRefDTO> getContents(Long workspaceId) {
        return contentRefService.toDtos(contentRefRepository
                .findAllByWorkspaceIdAndProviderAndParentRefIdIsNullOrderByLastModifiedAtDesc(workspaceId,
                        Provider.SLACK)
                .stream().filter(ref -> ref.getOwnerUserId() == null && !ref.isOriginDeleted()).limit(RECENT_LIMIT).toList());
    }

    /**
     * 사용자가 쓰거나 멘션된 최근 14일 메시지 (AI 업무 보조 후보 추출).
     * Slack 계정을 이메일로 찾지 못하면 빈 목록. [변경] 워크스페이스별 후보를 만들기 위해 workspaceId 추가
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<ContentRefDTO> getContentsByUser(Long workspaceId, Long userId) {
        return toDtos(findMessagesByUser(workspaceId, userId));
    }

    /** AI 업무 보조용: 작성자 정보까지 필요한 같은 파트 내부 호출 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<ContentRef> findMessagesByUser(Long workspaceId, Long userId) {
        Optional<String> slackId = findMySlackId(workspaceId, userId);
        if (slackId.isEmpty()) {
            return List.of();
        }
        LocalDateTime after = LocalDateTime.now(SlackApiClient.ZONE).minusDays(USER_MESSAGE_DAYS);
        LinkedHashSet<ContentRef> result = new LinkedHashSet<>(contentRefRepository
                .findAllByWorkspaceIdInAndProviderAndAuthorExternalIdInAndCreatedAtAfterOrderByCreatedAtDesc(
                        List.of(workspaceId), Provider.SLACK, List.of(slackId.get()), after));
        // 멘션은 <@U123> 또는 이름이 붙은 <@U123|철준> 형식이다.
        result.addAll(contentRefRepository.findByContentPattern(List.of(workspaceId), Provider.SLACK,
                "%<@" + slackId.get() + ">%", after));
        result.addAll(contentRefRepository.findByContentPattern(List.of(workspaceId), Provider.SLACK,
                "%<@" + slackId.get() + "|%", after));
        return result.stream().filter(ref -> ref.getOwnerUserId() == null && !ref.isOriginDeleted()).toList();
    }

    /** 통합 검색·협업 맥락의 상세. 스레드면 참여자 이름을 함께 준다. */
    public ContentDetailDTO getContentDetail(Long contentRefId) {
        ContentRef ref = contentRefRepository.findById(contentRefId)
                .filter(r -> r.getProvider() == Provider.SLACK && r.getOwnerUserId() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        List<ContentRef> thread = new ArrayList<>();
        thread.add(ref);
        if (ref.getParentRefId() == null) {
            thread.addAll(contentRefRepository.findAllByParentRefIdOrderByCreatedAtAsc(contentRefId));
        }
        List<String> participants = thread.stream().map(ContentRef::getAuthorName).filter(Objects::nonNull)
                .distinct().toList();
        String body = SlackMessageFormat.parse(ref.isOriginDeleted() ? ref.getSnapshot() : ref.getContent()).text();
        return new ContentDetailDTO(ref.getContentRefId(), Provider.SLACK, ref.getTitle(),
                slackDirectory.renderMentions(ref.getWorkspaceId(), body), ref.getDeepLink(), null,
                ref.getCreatedAt(), participants, null, ref.isOriginDeleted());
    }

    // ===================== 논의 분석용 (B 내부) =====================

    /** since 이후 새 답글이 달렸거나 수정된 스레드 */
    public List<ContentRefDTO> getUpdatedThreads(Long workspaceId, LocalDateTime since) {
        return contentRefService.toDtos(contentRefRepository.findUpdatedThreads(workspaceId, Provider.SLACK, since));
    }

    /**
     * 스레드의 root와 답글 중 after 이후 메시지 (after가 null이면 전체). 시간순
     * Slack에서 지운 답글은 뺀다. (AI 분석 입력과 논의 정리 화면의 대화 목록에 쓰인다)
     */
    public List<ThreadMessage> getThreadMessages(Long threadId, LocalDateTime after) {
        ContentRef root = contentRefRepository.findById(threadId)
                .filter(ref -> ref.getOwnerUserId() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        List<ContentRef> messages = new ArrayList<>();
        messages.add(root);
        contentRefRepository.findAllByParentRefIdOrderByCreatedAtAsc(threadId).stream()
                .filter(reply -> !reply.isOriginDeleted())
                .forEach(messages::add);
        return messages.stream()
                .filter(m -> after == null || m.getCreatedAt().isAfter(after)
                        || (m.getLastModifiedAt() != null && m.getLastModifiedAt().isAfter(after)))
                .map(m -> new ThreadMessage(m.getContentRefId(), m.getAuthorExternalId(), m.getAuthorName(),
                        SlackMessageFormat.parse(m.getContent()).text(), m.getCreatedAt(), m.getLastModifiedAt()))
                .toList();
    }

    public record ThreadMessage(Long contentRefId, String authorExternalId, String authorName, String text,
                                LocalDateTime createdAt, LocalDateTime lastModifiedAt) {
    }

    // ===================== 내부 =====================

    SlackMessageResponse toResponse(ContentRef ref, int replyCount, String mySlackId) {
        // 채널·스레드 화면의 지운 메시지는 Slack처럼 내용 대신 "삭제된 메시지"로 보여 준다.
        SlackMessageFormat.Parsed parsed = ref.isOriginDeleted()
                ? new SlackMessageFormat.Parsed(DELETED_TEXT, List.of())
                : SlackMessageFormat.parse(ref.getContent());
        boolean edited = ref.getLastModifiedAt() != null && ref.getCreatedAt() != null
                && ref.getLastModifiedAt().isAfter(ref.getCreatedAt());
        return new SlackMessageResponse(ref.getContentRefId(), ref.getChannelId(),
                SlackMessageFormat.tsOf(ref.getOriginId()), ref.getAuthorExternalId(), ref.getAuthorName(),
                slackDirectory.renderMentions(ref.getWorkspaceId(), parsed.text()),
                toAttachments(ref.getWorkspaceId(), parsed.attachments()),
                ref.getCreatedAt(), edited, replyCount, ref.getDeepLink(), ref.isOriginDeleted(), ref.isSyncFailed(),
                mySlackId != null && mySlackId.equals(ref.getAuthorExternalId()));
    }

    /** 첨부 목록. Slack 앱에서 올린 파일이면 파일 ID와, ToGather에서 Drive에 저장한 파일을 붙인다. */
    private List<SlackAttachmentResponse> toAttachments(Long workspaceId, List<SlackMessageFormat.Attachment> attachments) {
        if (attachments.isEmpty()) {
            return List.of();
        }
        List<String> fileIds = attachments.stream().map(a -> SlackMessageFormat.slackFileId(a.url()))
                .filter(Objects::nonNull).toList();
        Map<String, String> copies = fileIds.isEmpty() ? Map.of()
                : slackFileDriveCopyRepository.findAllByWorkspaceIdAndSlackFileIdIn(workspaceId, fileIds).stream()
                        .collect(Collectors.toMap(SlackFileDriveCopy::getSlackFileId,
                                SlackFileDriveCopy::getDriveFileId, (a, b) -> a));
        return attachments.stream().map(a -> {
            String fileId = SlackMessageFormat.slackFileId(a.url());
            return new SlackAttachmentResponse(a.name(), a.url(), fileId, fileId == null ? null : copies.get(fileId));
        }).toList();
    }

    static final String DELETED_TEXT = "이 메시지는 삭제되었습니다.";

    void checkLinkedChannel(Long workspaceId, String channelId) {
        if (!integrationService.getConnectionTargets(workspaceId, Provider.SLACK).contains(channelId)) {
            throw new BusinessException(ErrorCode.SLACK_CHANNEL_NOT_LINKED);
        }
    }

    /** 내가 연결한 Slack 계정. 연결하지 않았으면 로그인 이메일과 같은 Slack 사용자로 찾는다. */
    Optional<String> findMySlackId(Long workspaceId, Long userId) {
        Optional<String> own = integrationService.findOwnExternalAccountId(workspaceId, userId, Provider.SLACK)
                .filter(id -> id.contains(":"))
                .map(id -> id.substring(id.indexOf(':') + 1));
        if (own.isPresent()) {
            return own;
        }
        return findToken(workspaceId, userId).flatMap(t -> slackDirectory.findSlackUserId(workspaceId, t, userId));
    }

    /** 이름 조회·사용자 매핑용. 같은 Slack 워크스페이스면 누구의 토큰이든 된다. */
    private Optional<String> findToken(Long workspaceId, Long userId) {
        return teamTokenResolver.findTokenFor(workspaceId, Provider.SLACK, null, userId);
    }

    private List<ContentRefDTO> toDtos(Collection<ContentRef> refs) {
        return contentRefService.toDtos(refs);
    }
}
