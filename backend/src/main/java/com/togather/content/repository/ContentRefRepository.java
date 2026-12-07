package com.togather.content.repository;

import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.content.domain.ContentRef;
import jakarta.persistence.LockModeType;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface ContentRefRepository
    extends JpaRepository<ContentRef, Long> {

    Optional<ContentRef>
    findByWorkspaceIdAndProviderAndOriginId(
        Long workspaceId,
        Provider provider,
        String originId
    );

    /** 여러 워크스페이스에 걸친 팀 콘텐츠(개인 소유 아님) 조회. 일정이 어느 워크스페이스 것인지 가릴 때 쓴다. */
    List<ContentRef> findAllByProviderAndOriginIdInAndOwnerUserIdIsNull(Provider provider, Collection<String> originIds);

    /**
     * 채널의 스레드 root 목록 (최신순). Slack처럼 root를 지워도 답글이 남아 있으면 "삭제된 메시지" 자리로 보여 준다.
     * 답글 없이 지워진 root만 뺀다.
     */
    @Query(value = """
            select c from ContentRef c
            where c.workspaceId = :workspaceId and c.provider = :provider and c.channelId = :channelId
              and c.parentRefId is null
              and (c.isOriginDeleted = false or exists (
                    select r.contentRefId from ContentRef r where r.parentRefId = c.contentRefId and r.isOriginDeleted = false))
            order by c.createdAt desc
            """, countQuery = """
            select count(c) from ContentRef c
            where c.workspaceId = :workspaceId and c.provider = :provider and c.channelId = :channelId
              and c.parentRefId is null
              and (c.isOriginDeleted = false or exists (
                    select r.contentRefId from ContentRef r where r.parentRefId = c.contentRefId and r.isOriginDeleted = false))
            """)
    org.springframework.data.domain.Page<ContentRef> findChannelRoots(Long workspaceId, Provider provider, String channelId,
                                                                    org.springframework.data.domain.Pageable pageable);

    /** 같은 이름으로 시작하는 문서 (예: Notion 논의 정리 문서 제목에 번호를 붙일 때) */
    List<ContentRef> findAllByWorkspaceIdAndProviderAndTitleStartingWith(Long workspaceId, Provider provider,
                                                                        String titlePrefix);

    /** 한 사람의 개인 콘텐츠(예: Gmail)를 모든 워크스페이스에서 원본 ID로 찾는다. 같은 메일이 워크스페이스마다 따로 저장된다. */
    List<ContentRef> findAllByWorkspaceIdAndProviderAndOriginIdIn(Long workspaceId, Provider provider,
                                                                  Collection<String> originIds);

    List<ContentRef> findAllByProviderAndOwnerUserIdAndOriginIdIn(Provider provider, Long ownerUserId,
                                                                  Collection<String> originIds);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ContentRef> findLockedByWorkspaceIdAndProviderAndOriginId(
        Long workspaceId,
        Provider provider,
        String originId
    );

    List<ContentRef> findAllByWorkspaceIdAndProviderAndChannelIdAndContentType(
        Long workspaceId,
        Provider provider,
        String channelId,
        ContentType contentType
    );

    // =================================================
    // 개인 콘텐츠 (ownerUserId 조건 필수)
    // =================================================

    List<ContentRef>
    findAllByOwnerUserIdAndProviderOrderByLastModifiedAtDesc(
        Long ownerUserId,
        Provider provider
    );

    List<ContentRef>
    findAllByOwnerUserIdAndProviderAndLastModifiedAtGreaterThanEqualOrderByLastModifiedAtDesc(
        Long ownerUserId,
        Provider provider,
        LocalDateTime since
    );

    List<ContentRef>
    findAllByWorkspaceIdAndOwnerUserIdAndProviderOrderByLastModifiedAtDesc(
        Long workspaceId,
        Long ownerUserId,
        Provider provider
    );

    List<ContentRef>
    findAllByWorkspaceIdAndOwnerUserIdAndProviderAndLastModifiedAtGreaterThanEqualOrderByLastModifiedAtDesc(
        Long workspaceId,
        Long ownerUserId,
        Provider provider,
        LocalDateTime since
    );

    /**
     * 워크스페이스에서 연결한 내 개인 콘텐츠.
     * AI 업무 보조: Gmail.
     */
    List<ContentRef>
    findAllByWorkspaceIdAndOwnerUserIdAndProviderAndCreatedAtAfterOrderByCreatedAtDesc(
        Long workspaceId,
        Long ownerUserId,
        Provider provider,
        LocalDateTime after
    );

    // =================================================
    // 팀 콘텐츠 (Slack, Notion, Google Drive)
    // =================================================

    /**
     * 채널의 최상위 메시지 (답글 제외).
     */
    @Query("select c from ContentRef c where c.workspaceId = :workspaceId and c.provider = :provider "
            + "and c.channelId = :channelId and c.parentRefId is null and c.ownerUserId is null order by c.createdAt desc")
    Page<ContentRef>
    findByWorkspaceIdAndProviderAndChannelIdAndParentRefIdIsNullOrderByCreatedAtDesc(
        Long workspaceId,
        Provider provider,
        String channelId,
        Pageable pageable
    );

    /**
     * 원본에서 삭제되지 않은 최상위 메시지.
     * Slack 채널 화면.
     */
    @Query("select c from ContentRef c where c.workspaceId = :workspaceId and c.provider = :provider "
            + "and c.channelId = :channelId and c.parentRefId is null and c.ownerUserId is null "
            + "and c.isOriginDeleted = false order by c.createdAt desc")
    Page<ContentRef>
    findByWorkspaceIdAndProviderAndChannelIdAndParentRefIdIsNullAndIsOriginDeletedFalseOrderByCreatedAtDesc(
        Long workspaceId,
        Provider provider,
        String channelId,
        Pageable pageable
    );

    List<ContentRef>
    findAllByParentRefIdOrderByCreatedAtAsc(
        Long parentRefId
    );

    /** 채널에서 after 이후 작성된 최상위 메시지 중 원본이 남아 있는 것 (Slack 삭제 감지) */
    @Query("select c from ContentRef c where c.workspaceId = :workspaceId and c.provider = :provider "
            + "and c.channelId = :channelId and c.parentRefId is null and c.ownerUserId is null "
            + "and c.isOriginDeleted = false and c.createdAt >= :after")
    List<ContentRef> findAllByWorkspaceIdAndProviderAndChannelIdAndParentRefIdIsNullAndIsOriginDeletedFalseAndCreatedAtAfter(
            Long workspaceId, Provider provider, String channelId, LocalDateTime after);


    /**
     * 원본에서 삭제된 답글 ID 조회.
     * DB의 최신 삭제 상태를 확인한다.
     */
    @Query("""
        select c.contentRefId
        from ContentRef c
        where c.parentRefId = :parentRefId
          and c.isOriginDeleted = true
        """)
    List<Long> findDeletedReplyIds(
        Long parentRefId
    );

    /**
     * 워크스페이스·Provider별 최상위 콘텐츠.
     *
     * Google Drive:
     * 휴지통 파일 조회 시 사용한다.
     * Service에서 driveTrashed를 확인한다.
     */
    List<ContentRef>
    findAllByWorkspaceIdAndProviderAndParentRefIdIsNullOrderByLastModifiedAtDesc(
        Long workspaceId,
        Provider provider
    );

    /**
     * 선택한 채널·폴더의 삭제되지 않은 콘텐츠.
     *
     * Google Drive:
     * 연동한 폴더의 일반 파일 목록 조회.
     */
    List<ContentRef>
    findAllByWorkspaceIdAndProviderAndChannelIdAndIsOriginDeletedFalse(
        Long workspaceId,
        Provider provider,
        String channelId
    );

    /**
     * 작성자 기준 콘텐츠 조회.
     * AI 업무 보조: 본인이 작성한 메시지.
     */
    @Query("select c from ContentRef c where c.workspaceId in :workspaceIds and c.provider = :provider "
            + "and c.authorExternalId in :authorExternalIds and c.createdAt > :after "
            + "and c.ownerUserId is null order by c.createdAt desc")
    List<ContentRef>
    findAllByWorkspaceIdInAndProviderAndAuthorExternalIdInAndCreatedAtAfterOrderByCreatedAtDesc(
        Collection<Long> workspaceIds,
        Provider provider,
        Collection<String> authorExternalIds,
        LocalDateTime after
    );

    /**
     * 본문에 멘션이 들어간 메시지.
     */
    /**
     * 통합 검색의 낱말 찾기: 제목이나 본문에 검색어가 그대로 들어 있는 팀 콘텐츠 (최근 수정순).
     * pattern은 "%검색어%" 형태로, 검색어 안의 %, _, \ 는 \로 바꿔 넣는다.
     */
    @Query("""
        select c
        from ContentRef c
        where c.workspaceId = :workspaceId
          and c.provider in :providers
          and c.ownerUserId is null
          and c.isOriginDeleted = false
          and c.driveTrashed = false
          and (lower(c.title) like lower(:pattern) escape '\\'
               or lower(c.content) like lower(:pattern) escape '\\')
        order by c.lastModifiedAt desc
        """)
    List<ContentRef> searchByKeyword(
        Long workspaceId,
        Collection<Provider> providers,
        String pattern,
        org.springframework.data.domain.Pageable pageable
    );

    @Query("""
        select c
        from ContentRef c
        where c.workspaceId in :workspaceIds
          and c.provider = :provider
          and c.ownerUserId is null
          and c.createdAt > :after
          and c.content like :mentionPattern
        order by c.createdAt desc
        """)
    List<ContentRef> findByContentPattern(
        Collection<Long> workspaceIds,
        Provider provider,
        String mentionPattern,
        LocalDateTime after
    );

    /**
     * since 이후 수정되었거나
     * 새 답글이 달린 최상위 스레드.
     */
    @Query("""
        select p
        from ContentRef p
        where p.workspaceId = :workspaceId
          and p.provider = :provider
          and p.ownerUserId is null
          and p.parentRefId is null
          and p.isOriginDeleted = false
          and (
              p.lastModifiedAt > :since
              or exists (
                  select 1
                  from ContentRef c
                  where c.parentRefId = p.contentRefId
                    and c.createdAt > :since
              )
          )
        """)
    List<ContentRef> findUpdatedThreads(
        Long workspaceId,
        Provider provider,
        LocalDateTime since
    );

    // =================================================
    // 답글 수 집계
    // =================================================

    /**
     * 원본에서 삭제되지 않은 답글 수.
     */
    long countByParentRefIdAndIsOriginDeletedFalse(
        Long parentRefId
    );

    @Query("""
        select c.parentRefId as parentRefId,
               count(c) as count
        from ContentRef c
        where c.parentRefId in :parentRefIds
          and c.isOriginDeleted = false
        group by c.parentRefId
        """)
    List<ReplyCount> countByParentRefIds(
        Collection<Long> parentRefIds
    );

    interface ReplyCount {

        Long getParentRefId();

        Long getCount();
    }

    @Query("select c from ContentRef c where c.workspaceId = :workspaceId and c.ownerUserId = :ownerUserId "
            + "and c.provider = com.togather.common.enums.Provider.SLACK and c.originId like :originPattern "
            + "and c.createdAt > :after and c.isOriginDeleted = false order by c.createdAt desc")
    List<ContentRef> findPrivateSlackMessages(Long workspaceId, Long ownerUserId, String originPattern, LocalDateTime after);
}
