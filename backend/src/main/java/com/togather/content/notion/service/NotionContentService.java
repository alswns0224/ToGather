package com.togather.content.notion.service;

import com.togather.analysis.domain.DiscussionAnalysis;
import com.togather.analysis.repository.DiscussionAnalysisRepository;
import com.togather.common.enums.Provider;
import com.togather.common.event.WorkspaceEventService;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.access.ContentAccessService;
import com.togather.content.domain.ContentRef;
import com.togather.content.dto.ContentDetailDTO;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.notion.client.NotionApiClient;
import com.togather.content.notion.client.NotionApiClient.NotionDatabase;
import com.togather.content.notion.client.NotionApiClient.NotionPage;
import com.togather.content.notion.dto.NotionBlocksSaveRequest;
import com.togather.content.notion.dto.NotionDatabaseResponse;
import com.togather.content.notion.dto.NotionEditorResponse;
import com.togather.content.notion.dto.NotionPageDetailResponse;
import com.togather.content.notion.dto.NotionPageRequest;
import com.togather.content.notion.dto.NotionPageResponse;
import com.togather.content.repository.ContentRefRepository;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.TeamTokenResolver;
import com.togather.integration.client.NotionOAuthClient;
import com.togather.integration.service.IntegrationService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * C-03-04 NotionContentService (UC-05-01 ~ 04). 목록은 동기화해 둔 content_ref로 보여주고,
 * 문서를 열 때 Notion에서 최신 본문을 읽는다. 외부 API를 부르는 메서드는 트랜잭션 밖에서 실행한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotionContentService {

    private static final Duration DATABASE_CACHE_TTL = Duration.ofHours(1);

    private final ContentRefRepository contentRefRepository;
    private final ContentRefService contentRefService;
    private final DiscussionAnalysisRepository discussionAnalysisRepository;
    private final IntegrationService integrationService;
    private final TeamTokenResolver teamTokenResolver;
    private final NotionApiClient notionApiClient;
    private final NotionSyncAdapter notionSyncAdapter;
    private final WorkspaceEventService workspaceEventService;
    private final NotionBlockEditor notionBlockEditor;
    private final ContentAccessService contentAccess;

    private final Map<String, CachedDatabase> databases = new ConcurrentHashMap<>();

    // ===================== 화면 (UI-05) =====================

    /**
     * 새 문서를 만들 수 있는 곳: 연동한 데이터베이스(그 안에 행으로)와 페이지(그 아래 하위 페이지로).
     * 데이터베이스를 먼저 보여준다. 첫 번째가 기본 위치다.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<NotionDatabaseResponse> getDatabases(Long workspaceId, Long userId) {
        // 내 Notion 계정으로 열 수 있는 연동 대상에만 새 문서를 만들 수 있다.
        contentAccess.requireOwnConnection(workspaceId, userId, Provider.NOTION);
        Set<String> visible = contentAccess.visibleTargets(workspaceId, userId, Provider.NOTION);
        return createTargets(workspaceId).stream().filter(visible::contains).map(id -> {
            try {
                String token = token(workspaceId, id, userId);
                return NotionOAuthClient.isPageTarget(id)
                        ? new NotionDatabaseResponse(id, "📄 " + notionApiClient.getPage(token, NotionOAuthClient.pageId(id)).title())
                        : new NotionDatabaseResponse(id, "🗂 " + database(token, id).title());
            } catch (BusinessException e) {
                return new NotionDatabaseResponse(id, id);
            }
        }).toList();
    }

    /** 문서 목록: 내 Notion 계정으로 볼 수 있는 연동 대상의 문서만 (최근 수정순) */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<NotionPageResponse> getPages(Long workspaceId, Long userId) {
        contentAccess.requireOwnConnection(workspaceId, userId, Provider.NOTION);
        List<ContentRef> refs = contentAccess.filter(workspaceId, userId, activePages(workspaceId), ref -> ref);
        Set<Long> fromAnalysis = analysisPageIds(refs.stream().map(ContentRef::getContentRefId).toList());
        return refs.stream()
                .map(ref -> new NotionPageResponse(ref.getContentRefId(), ref.getOriginId(), ref.getChannelId(),
                        ref.getTitle(), ref.getLastModifiedAt(), ref.getDeepLink(),
                        fromAnalysis.contains(ref.getContentRefId()), ref.isOriginDeleted(), ref.isSyncFailed(),
                        ref.getParentOriginId()))
                .toList();
    }

    /** 문서 본문. Notion에서 최신 본문을 읽어 저장하고, 실패하면 저장된 본문을 보여준다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public NotionPageDetailResponse getPage(Long workspaceId, Long userId, Long contentRefId) {
        ContentRef ref = getPageRef(workspaceId, contentRefId);
        contentAccess.requireContent(workspaceId, userId, ref);
        boolean refreshFailed = false;
        boolean bodyEditable = false; // 최신 블록을 확인한 경우에만 본문 수정을 허용한다.
        if (!ref.isOriginDeleted()) {
            try {
                String token = token(workspaceId, ref.getChannelId(), userId);
                NotionPage page = notionApiClient.getPage(token, ref.getOriginId());
                if (page.archived()) {
                    contentRefService.markOriginDeleted(contentRefId);
                } else {
                    NotionApiClient.PageContent content = notionApiClient.getPageContent(token, page.id());
                    notionSyncAdapter.save(workspaceId, token, page, content.text(), ref.getChannelId());
                    bodyEditable = content.editable();
                }
            } catch (BusinessException e) {
                if (e.getErrorCode() == ErrorCode.RESOURCE_NOT_FOUND) {
                    // Notion은 공유가 해제된 페이지도 "없음"으로 답한다. 실제로 지워졌는지 다른 팀원 연결로 확인한다.
                    bodyEditable = reloadWithOtherConnection(workspaceId, ref);
                    refreshFailed = !bodyEditable && !getPageRef(workspaceId, contentRefId).isOriginDeleted();
                } else {
                    log.info("Notion 문서 새로고침 실패: workspaceId={}, error={}", workspaceId, e.getErrorCode());
                    refreshFailed = true;
                }
            }
        }
        ContentRef latest = getPageRef(workspaceId, contentRefId);
        return new NotionPageDetailResponse(latest.getContentRefId(), latest.getOriginId(), latest.getTitle(),
                latest.isOriginDeleted() ? latest.getSnapshot() : latest.getContent(), latest.getDeepLink(),
                latest.getLastModifiedAt(), !analysisPageIds(List.of(contentRefId)).isEmpty(),
                latest.isOriginDeleted(), refreshFailed, bodyEditable && !latest.isOriginDeleted());
    }

    /** 새 문서 (UC-05-02) */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ContentRefDTO createContent(Long workspaceId, Long userId, String title, String body, String targetId) {
        String resolved = resolveCreateTarget(workspaceId, targetId);
        contentAccess.requireTarget(workspaceId, userId, Provider.NOTION, resolved);
        String token = token(workspaceId, resolved, userId);
        NotionPage page = NotionOAuthClient.isPageTarget(resolved)
                ? notionApiClient.createChildPage(token, NotionOAuthClient.pageId(resolved), title, body)
                : notionApiClient.createPage(token, database(token, resolved), title, body);
        return saveOrFail(workspaceId, token, page, body, resolved);
    }

    /**
     * 목록에 있는 문서 아래에 하위 페이지로 만든다.
     * 페이지를 연동 대상으로 고른 경우만 된다. (데이터베이스 대상은 행만 가져오므로 행 아래 페이지는 동기화되지 않는다)
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ContentRefDTO createChildContent(Long workspaceId, Long userId, Long parentContentRefId, String title,
                                            String body) {
        ContentRef parent = getPageRef(workspaceId, parentContentRefId);
        contentAccess.requireContent(workspaceId, userId, parent);
        if (parent.isOriginDeleted()) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        if (!NotionOAuthClient.isPageTarget(parent.getChannelId())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        String token = token(workspaceId, parent.getChannelId(), userId);
        NotionPage page = notionApiClient.createChildPage(token, parent.getOriginId(), title, body);
        return saveOrFail(workspaceId, token, page, body, parent.getChannelId());
    }

    /** 확정된 분석 결과로 문서를 만든다 (B-08, 명세서 createContent(NotionPageRequest)) [결정 4] */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ContentRefDTO createContent(Long workspaceId, Long userId, NotionPageRequest request) {
        return createContent(workspaceId, userId, request.title(), request.body(), request.targetId());
    }

    /** 제목·본문 수정 (UC-05-03). null인 값은 바꾸지 않는다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ContentRefDTO updateContent(Long workspaceId, Long userId, Long contentRefId, String title, String body) {
        ContentRef ref = getPageRef(workspaceId, contentRefId);
        contentAccess.requireContent(workspaceId, userId, ref);
        if (ref.isOriginDeleted()) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        String token = token(workspaceId, ref.getChannelId(), userId);
        NotionPage page = notionApiClient.updatePage(token, ref.getOriginId(), titleProperty(token, ref), title, body);
        return saveOrFail(workspaceId, token, page, body != null ? body : ref.getContent(), ref.getChannelId());
    }

    /** 블록 단위 편집기 열기: 최신 제목과 블록 목록 (이미지·표가 있는 문서도 고칠 수 있게) */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public NotionEditorResponse getEditor(Long workspaceId, Long userId, Long contentRefId) {
        ContentRef ref = editableRef(workspaceId, userId, contentRefId);
        String token = token(workspaceId, ref.getChannelId(), userId);
        NotionPage page = notionApiClient.getPage(token, ref.getOriginId());
        return new NotionEditorResponse(page.title(), notionBlockEditor.read(token, ref.getOriginId()));
    }

    /** 블록 단위 편집 저장. 고친 블록만 Notion에 반영하고, 반영된 본문을 다시 읽어 저장한다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ContentRefDTO saveBlocks(Long workspaceId, Long userId, Long contentRefId, NotionBlocksSaveRequest request) {
        ContentRef ref = editableRef(workspaceId, userId, contentRefId);
        String token = token(workspaceId, ref.getChannelId(), userId);
        if (request.title() != null) {
            notionApiClient.updatePage(token, ref.getOriginId(), titleProperty(token, ref), request.title(), null);
        }
        notionBlockEditor.save(token, ref.getOriginId(), request.items());
        NotionPage page = notionApiClient.getPage(token, ref.getOriginId());
        return saveOrFail(workspaceId, token, page, notionApiClient.getPageText(token, page.id()), ref.getChannelId());
    }

    /** 이미지 파일을 Notion에 올린다. 돌려준 ID를 1시간 안에 saveBlocks의 이미지 칸에 넣어야 붙는다. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public String uploadImage(Long workspaceId, Long userId, Long contentRefId, String filename, String contentType,
                              byte[] bytes) {
        if (contentType == null || !contentType.startsWith("image/")) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        ContentRef ref = editableRef(workspaceId, userId, contentRefId);
        String token = token(workspaceId, ref.getChannelId(), userId);
        return notionApiClient.uploadFile(token, filename == null || filename.isBlank() ? "image" : filename,
                contentType, bytes);
    }

    private ContentRef editableRef(Long workspaceId, Long userId, Long contentRefId) {
        ContentRef ref = getPageRef(workspaceId, contentRefId);
        contentAccess.requireContent(workspaceId, userId, ref);
        if (ref.isOriginDeleted()) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
        }
        return ref;
    }

    /**
     * 휴지통으로 옮기고 원본 삭제로 표시한다. 연결된 Task·분석에서는 보관된 사본을 볼 수 있다. (UC-05-04)
     * 이미 Notion에서 삭제된 문서면 ToGather에 남은 보관본을 지운다. (팀 작업 연결·검색 색인도 함께 지워지고,
     * 이 문서로 만든 논의 정리는 남되 문서 연결만 끊긴다)
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public boolean deleteContent(Long workspaceId, Long userId, Long contentRefId) {
        ContentRef ref = getPageRef(workspaceId, contentRefId);
        contentAccess.requireContent(workspaceId, userId, ref);
        if (ref.isOriginDeleted()) {
            contentRefRepository.delete(ref);
            notifyChanged(workspaceId, ref.getChannelId());
            return true;
        }
        String token = token(workspaceId, ref.getChannelId(), userId);
        notionApiClient.archivePage(token, ref.getOriginId());
        contentRefService.markOriginDeleted(contentRefId);
        notifyChanged(workspaceId, ref.getChannelId());
        return true;
    }

    // ===================== 다른 파트 제공 (docs/shared-interfaces.md) =====================

    public List<ContentRefDTO> getContents(Long workspaceId) {
        return contentRefService.toDtos(activePages(workspaceId));
    }

    public ContentDetailDTO getContentDetail(Long contentRefId) {
        ContentRef ref = contentRefRepository.findById(contentRefId)
                .filter(r -> r.getProvider() == Provider.NOTION)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return new ContentDetailDTO(ref.getContentRefId(), Provider.NOTION, ref.getTitle(),
                ref.isOriginDeleted() ? ref.getSnapshot() : ref.getContent(), ref.getDeepLink(), null,
                ref.getCreatedAt(), List.of(), null, ref.isOriginDeleted());
    }

    // ===================== 내부 =====================

    private List<ContentRef> activePages(Long workspaceId) {
        return contentRefRepository
                .findAllByWorkspaceIdAndProviderAndParentRefIdIsNullOrderByLastModifiedAtDesc(workspaceId,
                        Provider.NOTION)
                .stream().filter(ref -> !ref.isOriginDeleted()).toList();
    }

    /** 데이터베이스를 연동 대상으로 고른 연결의 토큰 (TeamTokenResolver). Notion 통합은 공유받은 DB만 볼 수 있다. */
    /**
     * 내 토큰으로는 "없음"이었던 페이지를 다른 팀원 연결로 다시 읽는다.
     * 읽히면 그 내용으로 저장하고 true, 휴지통(archived)이면 원본 삭제로 표시, 아무도 못 읽으면 삭제로 단정하지 않고
     * 동기화 실패(접근 불가)로만 표시해 저장된 내용을 계속 보여 준다.
     */
    private boolean reloadWithOtherConnection(Long workspaceId, ContentRef ref) {
        for (String other : teamTokenResolver.allTokens(workspaceId, Provider.NOTION)) {
            try {
                NotionPage page = notionApiClient.getPage(other, ref.getOriginId());
                if (page.archived()) {
                    contentRefService.markOriginDeleted(ref.getContentRefId());
                    return false;
                }
                NotionApiClient.PageContent content = notionApiClient.getPageContent(other, page.id());
                notionSyncAdapter.save(workspaceId, other, page, content.text(), ref.getChannelId());
                return content.editable();
            } catch (BusinessException e) {
                if (e.getErrorCode() != ErrorCode.RESOURCE_NOT_FOUND) {
                    log.info("다른 연결로 Notion 문서 확인 실패: workspaceId={}, error={}", workspaceId, e.getErrorCode());
                }
            }
        }
        log.info("Notion 문서에 접근할 수 있는 연결이 없어 접근 불가로 표시: workspaceId={}, contentRefId={}",
                workspaceId, ref.getContentRefId());
        contentRefService.markSyncFailed(workspaceId, Provider.NOTION, ref.getOriginId());
        return false;
    }

    private String token(Long workspaceId, String databaseId, Long userId) {
        return teamTokenResolver.tokenFor(workspaceId, Provider.NOTION, databaseId, userId);
    }

    private ContentRefDTO saveOrFail(Long workspaceId, String token, NotionPage page, String body, String targetId) {
        ContentRefDTO saved = notionSyncAdapter.save(workspaceId, token, page, body == null ? "" : body, targetId);
        if (saved == null) {
            // Notion에는 반영됐으므로 다음 동기화에서 저장된다.
            throw new BusinessException(ErrorCode.INTERNAL_ERROR);
        }
        notifyChanged(workspaceId, targetId);
        return saved;
    }

    /** ToGather에서 작성·수정·삭제한 직후, 문서 화면을 보고 있는 다른 팀원에게 바로 알린다. */
    private void notifyChanged(Long workspaceId, String targetId) {
        workspaceEventService.publish(workspaceId, Provider.NOTION.name(), targetId);
    }

    private ContentRef getPageRef(Long workspaceId, Long contentRefId) {
        return contentRefRepository.findById(contentRefId)
                .filter(r -> r.getProvider() == Provider.NOTION && r.getWorkspaceId().equals(workspaceId))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
    }

    /** 새 문서를 만들 수 있는 연동 대상: 데이터베이스 먼저, 그다음 페이지 */
    private List<String> createTargets(Long workspaceId) {
        List<String> linked = integrationService.getConnectionTargets(workspaceId, Provider.NOTION);
        return Stream.concat(
                linked.stream().filter(id -> !NotionOAuthClient.isPageTarget(id)),
                linked.stream().filter(NotionOAuthClient::isPageTarget)).toList();
    }

    /**
     * 페이지 제목 속성 이름. 데이터베이스 행이면 그 데이터베이스의 제목 속성, 일반 페이지면 "title".
     * 페이지 대상 아래의 데이터베이스 행도 있으므로 연동 대상이 아니라 페이지의 실제 부모로 판단한다.
     */
    private String titleProperty(String token, ContentRef ref) {
        if (!NotionOAuthClient.isPageTarget(ref.getChannelId())) {
            return database(token, ref.getChannelId()).titleProperty();
        }
        String parentDatabase = notionApiClient.getPage(token, ref.getOriginId()).databaseId();
        return parentDatabase == null ? "title" : database(token, parentDatabase).titleProperty();
    }

    /** 문서를 만들 대상. 지정하지 않으면 데이터베이스를, 없으면 페이지를 쓴다. (논의 정리 결정 문서는 지정하지 않음) */
    private String resolveCreateTarget(Long workspaceId, String targetId) {
        List<String> linked = createTargets(workspaceId);
        if (linked.isEmpty()) {
            throw new BusinessException(ErrorCode.NOTION_DATABASE_NOT_LINKED);
        }
        if (targetId == null || targetId.isBlank()) {
            return linked.getFirst();
        }
        if (!linked.contains(targetId)) {
            throw new BusinessException(ErrorCode.NOTION_DATABASE_NOT_LINKED);
        }
        return targetId;
    }

    private Set<Long> analysisPageIds(List<Long> contentRefIds) {
        if (contentRefIds.isEmpty()) {
            return Set.of();
        }
        return discussionAnalysisRepository.findAllByNotionPageRefIdIn(contentRefIds).stream()
                .map(DiscussionAnalysis::getNotionPageRefId)
                .collect(Collectors.toSet());
    }

    private NotionDatabase database(String token, String databaseId) {
        CachedDatabase cached = databases.get(databaseId);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.database();
        }
        NotionDatabase database = notionApiClient.getDatabase(token, databaseId);
        databases.put(databaseId, new CachedDatabase(database, Instant.now().plus(DATABASE_CACHE_TTL)));
        return database;
    }

    private record CachedDatabase(NotionDatabase database, Instant expiresAt) {
    }
}
