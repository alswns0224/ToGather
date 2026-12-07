package com.togather.content.drive.service;

import com.togather.common.auth.WorkspaceAccessChecker;
import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.common.event.WorkspaceEventService;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;

import com.togather.content.access.ContentAccessService;
import com.togather.content.domain.ContentRef;
import com.togather.content.drive.client.DriveApiClient;
import com.togather.content.drive.client.DriveApiClient.DriveFile;
import com.togather.integration.client.OAuthProviderClient.TargetOption;
import com.togather.content.drive.dto.DriveUploadCandidate;
import com.togather.content.drive.dto.DriveUploadMode;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.repository.ContentRefRepository;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.ContentRefService.ContentRefUpsert;

import com.togather.integration.service.IntegrationService;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;

/**
 * Google Drive 콘텐츠 관리 서비스 (C-03).
 *
 * 기능:
 * 1. 연동된 폴더 목록 조회
 * 2. 파일 목록 조회
 * 3. 파일 상세 조회
 * 4. 휴지통 파일 목록 조회
 * 5. 최대 100MB 파일 업로드
 * 6. 파일 휴지통 이동
 * 7. 휴지통 파일 복원
 * 8. 파일 다운로드
 * 9. PDF 및 이미지 미리보기
 * 10. 콘텐츠 변경 시 SSE 이벤트 전송
 *
 * Google Drive 원본과 PostgreSQL ContentRef를
 * 함께 관리한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DriveContentService {

    private static final Provider PROVIDER =
        Provider.GOOGLE_DRIVE;

    private static final long MAX_UPLOAD_SIZE =
        DriveApiClient.MAX_UPLOAD_SIZE;

    private final ContentRefRepository contentRefRepository;
    private final ContentRefService contentRefService;
    private final IntegrationService integrationService;
    private final ContentAccessService contentAccess;
    private final WorkspaceAccessChecker workspaceAccessChecker;
    private final DriveApiClient driveApiClient;
    private final DriveOwnerAccess ownerAccess;
    private final DriveTreeLocator locator;
    private final WorkspaceEventService workspaceEventService;
    private final DriveTextExtractor textExtractor;
    private final Set<UploadKey> activeUploads = ConcurrentHashMap.newKeySet();

    private record UploadKey(String folderId, String name) {
    }

    public List<DriveUploadCandidate> getUploadCandidates(Long workspaceId, Long userId, String folderId, String name) {
        validateFileName(name);
        String token = resolveToken(workspaceId, userId, uploadRoot(workspaceId, userId, folderId));
        return driveApiClient.findFilesByName(token, folderId, DriveApiClient.normalizeFileName(name)).stream()
                .filter(file -> file.isDirectChildOf(folderId))
                .map(DriveUploadCandidate::from).toList();
    }

    /**
     * 1. 연동된 Google Drive 폴더 목록.
     *
     * 파일 업로드 화면에서 폴더를 선택할 때 사용한다.
     */
    public List<String> getFolders(
        Long workspaceId,
        Long userId
    ) {

        workspaceAccessChecker.checkMember(
            workspaceId,
            userId
        );

        return getSelectedFolders(workspaceId, userId).stream().distinct().toList();
    }

    /**
     * 업로드할 폴더 고르기용: 연동한 폴더 ID와 이름. (연동 관리에서 폴더를 고를 때 저장한 이름)
     */
    public List<DriveFolderResponse> getFolderNames(Long workspaceId, Long userId) {
        workspaceAccessChecker.checkMember(workspaceId, userId);
        List<String> visible = getSelectedFolders(workspaceId, userId);
        return integrationService.getConnectionTargetNames(workspaceId, PROVIDER).entrySet().stream()
            .filter(e -> visible.contains(e.getKey()))
            .map(e -> new DriveFolderResponse(e.getKey(), e.getValue()))
            .toList();
    }

    /** @param name 폴더 이름 (모르면 null) */
    public record DriveFolderResponse(String folderId, String name) {
    }

    /** ancestors는 가장 위의 연동 폴더부터 실제 직계 부모까지이며, 연동 범위 밖 경로는 내보내지 않는다. */
    public record DriveFolderHierarchyResponse(String folderId, String name, List<DriveFolderResponse> ancestors) {
    }

    public List<DriveFolderHierarchyResponse> getFolderHierarchy(Long workspaceId, Long userId) {
        List<DriveFolderResponse> folders = getFolderNames(workspaceId, userId);
        if (folders.isEmpty()) return List.of();
        String token = integrationService.getAccessToken(workspaceId, userId, PROVIDER);
        Set<String> selected = folders.stream().map(DriveFolderResponse::folderId).collect(java.util.stream.Collectors.toSet());
        Map<String, Optional<DriveFile>> metadata = new HashMap<>();
        return folders.stream().map(folder -> {
            DriveFile file = folderMetadata(token, folder.folderId(), metadata)
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
            return new DriveFolderHierarchyResponse(folder.folderId(),
                    file.name() == null ? folder.name() : file.name(), folderAncestors(token, file, selected, metadata));
        }).toList();
    }

    private List<DriveFolderResponse> folderAncestors(String token, DriveFile folder, Set<String> selected,
                                                     Map<String, Optional<DriveFile>> metadata) {
        List<DriveFolderResponse> reverse = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        visited.add(folder.id());
        DriveFile current = folder;
        int lastSelected = -1;
        for (int depth = 0; depth < 32; depth++) {
            if (current.parents().isEmpty()) break;
            String parentId = current.parents().getFirst();
            if (!visited.add(parentId)) return List.of();
            Optional<DriveFile> parent = folderMetadata(token, parentId, metadata);
            if (parent.isEmpty() || parent.get().trashed()
                    || !"application/vnd.google-apps.folder".equals(parent.get().mimeType())) break;
            current = parent.get();
            reverse.add(new DriveFolderResponse(current.id(), current.name()));
            if (selected.contains(current.id())) lastSelected = reverse.size() - 1;
            if (depth == 31 && !current.parents().isEmpty()) return List.of();
        }
        if (lastSelected < 0) return List.of();
        List<DriveFolderResponse> result = new ArrayList<>(reverse.subList(0, lastSelected + 1));
        Collections.reverse(result);
        return List.copyOf(result);
    }

    private Optional<DriveFile> folderMetadata(String token, String id, Map<String, Optional<DriveFile>> metadata) {
        return metadata.computeIfAbsent(id, key -> {
            try { return Optional.ofNullable(driveApiClient.getFileMetadata(token, key)); }
            catch (BusinessException failure) {
                if (failure.getErrorCode() == ErrorCode.RESOURCE_NOT_FOUND
                        || failure.getErrorCode() == ErrorCode.CONTENT_ACCESS_DENIED) return Optional.empty();
                throw failure;
            }
        });
    }

    /** @param fileCount 이 폴더 바로 안의 파일 수 (하위 폴더 제외). 확인하지 못했으면 null */
    public record DriveSubfolderResponse(String id, String name, Integer fileCount) {

        public DriveSubfolderResponse(String id, String name) {
            this(id, name, null);
        }
    }

    public record DriveDirectFileResponse(
        String id, String name, String mimeType,
        String webViewLink, String modifiedAt, Long fileSize
    ) {
    }

    public List<DriveSubfolderResponse> getSubfolders(
        Long workspaceId,
        Long userId,
        String parentFolderId
    ) {

        workspaceAccessChecker.checkMember(
            workspaceId,
            userId
        );

        List<String> selectedFolders =
            getSelectedFolders(workspaceId, userId);

        if (selectedFolders.isEmpty()) {
            return List.of();
        }

        String token = browseToken(workspaceId, userId, parentFolderId, selectedFolders);

        return driveApiClient.listSubfolders(token, parentFolderId).stream()
            .map(f -> new DriveSubfolderResponse(f.id(), f.name(), countFiles(token, f.id())))
            .toList();
    }

    /** 폴더 바로 안의 파일 수. 폴더를 열었을 때 보이는 파일 목록과 같은 기준이다. 실패하면 null (목록은 그대로 보여 준다) */
    private Integer countFiles(String token, String folderId) {
        try {
            return driveApiClient.listFolderFiles(token, folderId).size();
        } catch (BusinessException e) {
            log.info("Drive 폴더 파일 수 확인 실패: folderId={}, error={}", folderId, e.getErrorCode());
            return null;
        }
    }

    public List<DriveDirectFileResponse> getDirectFiles(
        Long workspaceId,
        Long userId,
        String folderId
    ) {

        workspaceAccessChecker.checkMember(workspaceId, userId);

        List<String> selectedFolders = getSelectedFolders(workspaceId, userId);
        if (selectedFolders.isEmpty()) {
            return List.of();
        }

        String token = browseToken(workspaceId, userId, folderId, selectedFolders);

        return driveApiClient.listFolderFiles(token, folderId).stream()
            .map(f -> new DriveDirectFileResponse(
                f.id(), f.name(), f.mimeType(), f.webViewLink(),
                f.modifiedAt() != null ? f.modifiedAt().toString() : null,
                f.fileSize()
            ))
            .toList();
    }

    /**
     * 연동 폴더(또는 그 아래 폴더) 안에 새 폴더를 만든다. 팀원이 만들어도 팀장 토큰으로 만들어 팀장 소유가 된다.
     * 연동 폴더 바로 아래에 만들면 새 폴더도 연동 폴더에 더한다. (선택 창에서 폴더를 고르면 하위 폴더도 함께 고르는 것과 같은 규칙)
     */
    public DriveSubfolderResponse createFolder(Long workspaceId, Long userId, String parentFolderId, String name) {
        workspaceAccessChecker.checkMember(workspaceId, userId);
        validateFileName(name);
        String folderName = name.trim();
        String rootId = uploadRoot(workspaceId, userId, parentFolderId);
        String token = resolveToken(workspaceId, userId, rootId);

        DriveApiClient.DriveItem folder = driveApiClient.createFolder(token, folderName, parentFolderId, Map.of());

        if (getSelectedFolders(workspaceId, userId).contains(parentFolderId)) {
            integrationService.addDriveTargets(workspaceId,
                List.of(new TargetOption(folder.id(), folder.name(), parentFolderId)));
            // 팀원별로 잠깐 저장해 둔 "볼 수 있는 연동 폴더"를 버려야 새 폴더가 바로 연동 폴더로 보인다.
            contentAccess.forget(workspaceId, null);
        }
        publishDriveChanged(workspaceId, rootId);
        log.info("Drive 폴더 생성: workspaceId={}, parent={}, folderId={}", workspaceId, parentFolderId, folder.id());
        return new DriveSubfolderResponse(folder.id(), folder.name());
    }

    /** 연동 폴더 안의 폴더만 둘러볼 수 있다. 그 연동 폴더의 토큰을 돌려준다. */
    private String browseToken(Long workspaceId, Long userId, String folderId, List<String> selectedFolders) {
        String token = ownerAccess.operationToken(workspaceId, selectedFolders.getFirst(), userId);
        String rootId = selectedFolders.contains(folderId) ? folderId
            : locator.rootOf(token, folderId, selectedFolders)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        return rootId.equals(selectedFolders.getFirst()) ? token
            : ownerAccess.operationToken(workspaceId, rootId, userId);
    }

    /** 업로드할 폴더(연동 폴더 또는 그 아래 폴더)가 속한 연동 폴더 */
    private String uploadRoot(Long workspaceId, Long userId, String folderId) {
        List<String> selectedFolders = getSelectedFolders(workspaceId, userId);
        if (folderId == null || folderId.isBlank() || selectedFolders.isEmpty()) {
            throw new BusinessException(ErrorCode.INTEGRATION_TARGET_NOT_SELECTED);
        }
        if (selectedFolders.contains(folderId)) {
            return folderId;
        }
        String token = ownerAccess.operationToken(workspaceId, selectedFolders.getFirst(), userId);
        return locator.rootOf(token, folderId, selectedFolders)
            .orElseThrow(() -> new BusinessException(ErrorCode.INTEGRATION_TARGET_NOT_SELECTED));
    }

    /**
     * 2. Google Drive 파일 목록 조회.
     *
     * folderId가 없으면 연동된 모든 폴더 조회.
     * folderId가 있으면 해당 폴더만 조회.
     *
     * 원본에서 삭제된 파일은 제외한다.
     */
    public List<ContentRefDTO> getFiles(
        Long workspaceId,
        Long userId,
        String folderId
    ) {

        workspaceAccessChecker.checkMember(
            workspaceId,
            userId
        );

        List<String> selectedFolders =
            getSelectedFolders(workspaceId, userId);

        if (selectedFolders.isEmpty()) {
            return List.of();
        }

        List<String> folders;

        if (folderId == null || folderId.isBlank()) {

            folders = selectedFolders;

        } else {

            if (!selectedFolders.contains(folderId)) {
                throw new BusinessException(
                    ErrorCode.INTEGRATION_TARGET_NOT_SELECTED
                );
            }

            folders = List.of(folderId);
        }

        List<ContentRef> files =
            folders.stream()
                .distinct()
                .flatMap(id ->
                    contentRefRepository
                        .findAllByWorkspaceIdAndProviderAndChannelIdAndIsOriginDeletedFalse(
                            workspaceId,
                            PROVIDER,
                            id
                        )
                        .stream()
                )
                .filter(
                    ref -> ref.getContentType()
                        == ContentType.FILE
                )
                .sorted(
                    Comparator.comparing(
                        ContentRef::getLastModifiedAt,
                        Comparator.nullsFirst(
                            Comparator.naturalOrder()
                        )
                    ).reversed()
                )
                .toList();

        return contentRefService.toDtos(files).stream().map(DriveContentService::withoutBody).toList();
    }

    /**
     * 3. 파일 상세 조회.
     */
    public ContentRefDTO getFile(
        Long workspaceId,
        Long userId,
        Long contentRefId
    ) {

        ContentRef file = requireFile(
            workspaceId,
            userId,
            contentRefId,
            false
        );

        return withoutBody(contentRefService.getContentRef(
            file.getContentRefId()
        ));
    }

    /**
     * 4. 휴지통 파일 목록 조회.
     *
     * ContentRef에 저장된 파일 중
     * Drive 휴지통에 있는 것으로 확인된 항목을 조회한다.
     *
     * 이 목록은 실제 Google Drive 휴지통 전체가 아니라
     * ToGather에서 이전에 수집한 파일을 기준으로 한다.
     */
    public List<ContentRefDTO> getTrashFiles(
        Long workspaceId,
        Long userId
    ) {

        workspaceAccessChecker.checkMember(
            workspaceId,
            userId
        );

        List<String> selectedFolders =
            getSelectedFolders(workspaceId, userId);

        if (selectedFolders.isEmpty()) {
            return List.of();
        }

        List<ContentRef> deletedFiles =
            contentRefRepository
                .findAllByWorkspaceIdAndProviderAndParentRefIdIsNullOrderByLastModifiedAtDesc(
                    workspaceId,
                    PROVIDER
                )
                .stream()
                .filter(ContentRef::isDriveTrashed)
                .filter(
                    ref -> ref.getContentType()
                        == ContentType.FILE
                )
                .filter(
                    ref -> selectedFolders.contains(
                        ref.getChannelId()
                    )
                )
                .toList();

        return contentRefService.toDtos(
            deletedFiles
        ).stream().map(DriveContentService::withoutBody).toList();
    }

    /**
     * 검색용으로 저장한 파일 본문은 화면에 보내지 않는다. (파일마다 수만 자가 될 수 있다)
     * 화면은 "파일 유형"·"설명"만 쓴다.
     */
    static ContentRefDTO withoutBody(ContentRefDTO dto) {
        String content = dto.content();
        if (content == null || !content.contains(DriveSyncAdapter.BODY_MARKER)) {
            return dto;
        }
        return new ContentRefDTO(dto.contentRefId(), dto.provider(), dto.contentType(), dto.externalId(), dto.title(),
            content.substring(0, content.indexOf(DriveSyncAdapter.BODY_MARKER)), dto.deepLink(), dto.fileFormat(),
            dto.lastModifiedAt(), dto.messageCount(), dto.syncFailed(), dto.fileSize());
    }

    /**
     * 5. 기존 byte[] 업로드 호환 메서드.
     *
     * 기존 코드에서 byte[]를 전달할 수 있도록 유지한다.
     *
     * 실제 프론트엔드 Controller는
     * 아래 Path 방식 사용을 권장한다.
     */
    public ContentRefDTO uploadFile(
        Long workspaceId,
        Long userId,
        String folderId,
        String fileName,
        String mimeType,
        byte[] fileBytes
    ) {

        validateFileName(fileName);

        if (fileBytes == null
            || fileBytes.length == 0
            || fileBytes.length > MAX_UPLOAD_SIZE) {

            throw new BusinessException(
                ErrorCode.INVALID_INPUT
            );
        }

        // 업로드 권한 검증 (팀원이 올려도 팀장 토큰으로 올려 팀장 소유가 된다)
        String rootId = uploadRoot(workspaceId, userId, folderId);
        String token = resolveToken(
            workspaceId,
            userId,
            rootId
        );

        DriveFile uploaded = driveApiClient.uploadFile(
            token,
            folderId,
            fileName,
            mimeType,
            fileBytes
        );

        ContentRefDTO result = saveUploaded(workspaceId, rootId, folderId, fileName, uploaded, token);

        publishDriveChanged(
            workspaceId,
            rootId
        );

        return result;
    }

    /**
     * 6. Google Drive 파일 업로드.
     *
     * 최대 100MB.
     *
     * 파일을 전체 byte[]로 변환하지 않고
     * Path를 DriveApiClient에 전달한다.
     *
     * DriveApiClient가 4MB 단위로 분할 전송한다.
     */
    public ContentRefDTO uploadFile(
        Long workspaceId,
        Long userId,
        String folderId,
        String fileName,
        String mimeType,
        Path localFile
    ) {
        return uploadFile(workspaceId, userId, folderId, fileName, mimeType, localFile,
                DriveUploadMode.CREATE_NEW, null, null);
    }

    public ContentRefDTO uploadFile(Long workspaceId, Long userId, String folderId, String fileName,
                                     String mimeType, Path localFile, DriveUploadMode mode,
                                     String targetFileId, String expectedVersion) {

        validateFileName(fileName);

        if (localFile == null
            || !Files.isRegularFile(localFile)) {

            throw new BusinessException(
                ErrorCode.INVALID_INPUT
            );
        }

        long fileSize;

        try {

            fileSize = Files.size(localFile);

        } catch (IOException e) {

            throw new BusinessException(
                ErrorCode.EXTERNAL_API_ERROR
            );
        }

        if (fileSize == 0
            || fileSize > MAX_UPLOAD_SIZE) {

            throw new BusinessException(
                ErrorCode.INVALID_INPUT
            );
        }

        // 워크스페이스 및 폴더 권한 확인 (팀원이 올려도 팀장 토큰으로 올려 팀장 소유가 된다)
        String rootId = uploadRoot(workspaceId, userId, folderId);
        String token = resolveToken(
            workspaceId,
            userId,
            rootId
        );

        if (mode == null || (mode != DriveUploadMode.OVERWRITE && (targetFileId != null || expectedVersion != null))
                || (mode == DriveUploadMode.OVERWRITE && (targetFileId == null || targetFileId.isBlank()
                    || expectedVersion == null || !expectedVersion.matches("[0-9]{1,20}")))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        String canonicalName = DriveApiClient.normalizeFileName(fileName);
        UploadKey key = new UploadKey(folderId, canonicalName);
        if (!activeUploads.add(key)) throw new BusinessException(ErrorCode.DRIVE_UPLOAD_IN_PROGRESS);
        try {
            DriveFile uploaded;
            if (mode == DriveUploadMode.OVERWRITE) {
                DriveFile target = driveApiClient.getFileMetadata(token, targetFileId);
                if (target == null || !targetFileId.equals(target.id()) || !target.isDirectChildOf(folderId)) {
                    throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND);
                }
                if (!canonicalName.equals(target.name()) || !Objects.equals(expectedVersion, target.version())) {
                    throw new BusinessException(ErrorCode.DRIVE_FILE_CHANGED);
                }
                if (!target.canOverwrite()) {
                    throw new BusinessException(ErrorCode.INVALID_INPUT, "이 파일은 내용을 덮어쓸 수 없습니다. 새 파일로 저장해 주세요.");
                }
                uploaded = driveApiClient.overwriteFile(token, targetFileId, canonicalName, mimeType, localFile);
                if (uploaded == null || !targetFileId.equals(uploaded.id())) {
                    throw new BusinessException(ErrorCode.EXTERNAL_API_ERROR);
                }
            } else {
                if (mode == DriveUploadMode.ASK && !driveApiClient.findFilesByName(token, folderId, canonicalName).isEmpty()) {
                    throw new BusinessException(ErrorCode.DRIVE_FILE_NAME_CONFLICT);
                }
                uploaded = driveApiClient.uploadFile(token, folderId, canonicalName, mimeType, localFile);
            }
            ContentRefDTO result = saveUploaded(workspaceId, rootId, folderId, canonicalName, uploaded, token);
            publishDriveChanged(workspaceId, rootId);
            log.info("Drive upload completed: workspaceId={}, fileId={}", workspaceId, uploaded.id());
            return result;
        } finally {
            activeUploads.remove(key);
        }
    }

    /**
     * 8. Google Drive 휴지통에 있는 파일 복원.
     *
     * ToGather 휴지통(휴지통 폴더)은 DriveTrashService가 맡는다. 여기서는 Drive 웹에서 Google Drive 휴지통으로
     * 보낸 수집 파일을 되살린다. 이전에 ToGather에서 수집했던 파일만 복원한다.
     *
     * 복원 후 ContentRefService.upsert()로
     * 최신 메타데이터를 반영한다.
     */
    public ContentRefDTO restoreFile(
        Long workspaceId,
        Long userId,
        Long contentRefId
    ) {

        ContentRef file = requireFile(
            workspaceId,
            userId,
            contentRefId,
            true
        );

        String folderId = file.getChannelId();

        String token = resolveToken(
            workspaceId,
            userId,
            folderId
        );

        DriveFile remote = driveApiClient.getFileMetadata(
            token,
            file.getOriginId()
        );

        // 현재 원본이 다른 폴더로 이동된 경우
        if (!remote.parents().contains(folderId)) {

            throw new BusinessException(
                ErrorCode.RESOURCE_NOT_FOUND
            );
        }

        DriveFile restored;

        if (remote.trashed()) {

            // 실제 Google Drive 파일 복원
            restored = driveApiClient.restoreFile(
                token,
                file.getOriginId()
            );

        } else {

            // Google Drive에서 이미 복원된 상태
            restored = remote;
        }

        // PostgreSQL 메타데이터 갱신
        ContentRefDTO result = saveUploadedFile(
            workspaceId,
            folderId,
            restored.name(),
            restored,
            token
        );

        publishDriveChanged(
            workspaceId,
            folderId
        );

        log.info(
            "Drive file restored: workspaceId={}, contentRefId={}",
            workspaceId,
            contentRefId
        );

        return result;
    }

    /**
     * 9. 다운로드 및 미리보기 준비.
     *
     * 사용자가 접근 가능한 파일인지 검증하고
     * Google Drive 원본의 MIME 타입을 확인한다.
     *
     * 반환하는 DriveTransfer에는 액세스 토큰이
     * 포함되므로 브라우저에 JSON으로 반환하지 않는다.
     */
    public DriveTransfer prepareTransfer(
        Long workspaceId,
        Long userId,
        Long contentRefId,
        boolean preview
    ) {

        ContentRef file = requireFile(
            workspaceId,
            userId,
            contentRefId,
            false
        );

        String folderId = file.getChannelId();

        String token = resolveToken(
            workspaceId,
            userId,
            folderId
        );

        DriveFile remote = driveApiClient.getFileMetadata(
            token,
            file.getOriginId()
        );

        // 선택한 폴더의 살아있는 파일인지 확인
        if (!remote.isDirectChildOf(folderId)) {

            throw new BusinessException(
                ErrorCode.RESOURCE_NOT_FOUND
            );
        }

        String originalMime =
            remote.mimeType() != null
                ? remote.mimeType()
                : "application/octet-stream";

        boolean googleNative =
            originalMime.startsWith(
                "application/vnd.google-apps."
            );

        boolean exportPdf =
            DriveApiClient.isPdfExportable(
                originalMime
            );

        // 다운로드를 지원하지 않는 Google 고유 형식
        if (googleNative && !exportPdf) {

            throw new BusinessException(
                ErrorCode.INVALID_INPUT
            );
        }

        // Google 문서 형식은 PDF로 내보내기
        String servedMime =
            exportPdf
                ? "application/pdf"
                : originalMime;

        // 브라우저에 직접 표시해도 되는 형식만 허용
        boolean safePreview =
            servedMime.equals("application/pdf")
                || servedMime.equals("text/plain")
                || servedMime.equals("image/png")
                || servedMime.equals("image/jpeg")
                || servedMime.equals("image/gif")
                || servedMime.equals("image/webp");

        if (preview && !safePreview) {

            throw new BusinessException(
                ErrorCode.INVALID_INPUT
            );
        }

        String name = remote.name() != null
            ? remote.name()
            : file.getOriginId();

        if (exportPdf) {
            name += ".pdf";
        }

        // 응답 헤더에서 안전하게 사용할 파일명
        name = name.replace('\\', '/');

        name = name.substring(
            name.lastIndexOf('/') + 1
        );

        name = name.replace("\r", "")
            .replace("\n", "");

        return new DriveTransfer(
            token,
            remote.id(),
            name,
            servedMime,
            originalMime
        );
    }

    /**
     * 10. Google Drive 파일 데이터 전송.
     *
     * 실제 파일 데이터는 클라이언트로 스트리밍한다.
     * 전체 파일을 서버 메모리에 적재하지 않는다.
     */
    public void transfer(
        DriveTransfer transfer,
        OutputStream output
    ) throws IOException {

        driveApiClient.streamFile(
            transfer.accessToken(),
            transfer.fileId(),
            transfer.originalMimeType(),
            output
        );
    }

    /**
     * Controller 내부에서만 사용하는 전송 정보.
     *
     * accessToken은 외부 응답에 노출하면 안 된다.
     */
    public record DriveTransfer(
        String accessToken,
        String fileId,
        String fileName,
        String mimeType,
        String originalMimeType
    ) {}

    /**
     * 11. 파일 접근 권한 확인.
     *
     * allowDeleted = false:
     * 삭제되지 않은 파일만 허용
     *
     * allowDeleted = true:
     * 삭제 표시된 파일도 접근 허용
     */
    private ContentRef requireFile(
        Long workspaceId,
        Long userId,
        Long contentRefId,
        boolean allowDeleted
    ) {

        workspaceAccessChecker.checkMember(
            workspaceId,
            userId
        );

        ContentRef file = contentRefRepository
            .findById(contentRefId)
            .orElseThrow(() ->
                new BusinessException(
                    ErrorCode.RESOURCE_NOT_FOUND
                )
            );

        if (!workspaceId.equals(file.getWorkspaceId())
            || file.getProvider() != PROVIDER
            || file.getContentType() != ContentType.FILE
            || (!allowDeleted && file.isOriginDeleted())) {

            throw new BusinessException(
                ErrorCode.RESOURCE_NOT_FOUND
            );
        }

        if (!getSelectedFolders(workspaceId, userId)
            .contains(file.getChannelId())) {

            throw new BusinessException(
                ErrorCode.RESOURCE_NOT_FOUND
            );
        }

        return file;
    }

    /**
     * 12. Google Drive 토큰 획득.
     *
     * 연동 관리에서 선택된 폴더에 대한
     * 액세스 토큰만 사용한다.
     */
    private String resolveToken(
        Long workspaceId,
        Long userId,
        String folderId
    ) {

        workspaceAccessChecker.checkMember(
            workspaceId,
            userId
        );

        if (folderId == null
            || folderId.isBlank()
            || !getSelectedFolders(workspaceId, userId)
            .contains(folderId)) {

            throw new BusinessException(
                ErrorCode.INTEGRATION_TARGET_NOT_SELECTED
            );
        }

        // 팀 Drive는 팀장 소유라 팀장 토큰으로 한다. (팀장이 아직 연동하지 않았으면 폴더를 고른 사람의 토큰)
        return ownerAccess.operationToken(
            workspaceId,
            folderId,
            userId
        );
    }

    /**
     * 13. 연동 관리에서 선택한 Drive 폴더 조회.
     */
    /** 팀이 고른 폴더 중 내 Google 계정으로 열 수 있는 폴더 (원본 권한과 같게). 내 계정을 연동해야 한다. */
    private List<String> getSelectedFolders(
        Long workspaceId,
        Long userId
    ) {

        contentAccess.requireOwnConnection(workspaceId, userId, PROVIDER);
        Set<String> visible = contentAccess.visibleTargets(workspaceId, userId, PROVIDER);
        return integrationService.getConnectionTargets(
            workspaceId,
            PROVIDER
        ).stream().filter(visible::contains).toList();
    }

    /**
     * 14. 파일명 검증.
     */
    private static void validateFileName(
        String fileName
    ) {

        if (fileName == null
            || fileName.isBlank()
            || fileName.length() > 255
            || fileName.indexOf('\0') >= 0) {

            throw new BusinessException(
                ErrorCode.INVALID_INPUT
            );
        }
    }

    /**
     * 연동 폴더 바로 아래에 올린 파일은 수집 목록(ContentRef)에 저장한다. 하위 폴더에 올린 파일은 수집하지 않으므로
     * (하위 폴더는 Drive에서 바로 조회한다) ID 없이 업로드 결과만 돌려준다.
     */
    private ContentRefDTO saveUploaded(Long workspaceId, String rootId, String folderId, String requestedName,
                                       DriveFile uploaded, String token) {
        if (rootId.equals(folderId)) {
            return saveUploadedFile(workspaceId, folderId, requestedName, uploaded, token);
        }
        if (uploaded == null || uploaded.id() == null || uploaded.id().isBlank()) {
            throw new BusinessException(ErrorCode.EXTERNAL_API_ERROR);
        }
        return new ContentRefDTO(null, PROVIDER, ContentType.FILE, uploaded.id(),
            uploaded.name() != null ? uploaded.name() : requestedName,
            "파일 유형: " + (uploaded.mimeType() != null ? uploaded.mimeType() : "application/octet-stream"),
            uploaded.webViewLink(), null, uploaded.modifiedAt(), 0, false, uploaded.fileSize());
    }

    /**
     * 15. 업로드·복원된 파일의 메타데이터 저장.
     */
    private ContentRefDTO saveUploadedFile(
        Long workspaceId,
        String folderId,
        String requestedName,
        DriveFile uploaded,
        String token
    ) {

        if (uploaded == null
            || uploaded.id() == null
            || uploaded.id().isBlank()) {

            throw new BusinessException(
                ErrorCode.EXTERNAL_API_ERROR
            );
        }

        LocalDateTime now =
            LocalDateTime.now(DriveApiClient.ZONE);

        LocalDateTime createdAt =
            uploaded.createdAt() != null
                ? uploaded.createdAt()
                : now;

        LocalDateTime modifiedAt =
            uploaded.modifiedAt() != null
                ? uploaded.modifiedAt()
                : createdAt;

        String mime =
            uploaded.mimeType() != null
                ? uploaded.mimeType()
                : "application/octet-stream";

        String content =
            "파일 유형: " + mime;

        if (uploaded.description() != null
            && !uploaded.description().isBlank()) {

            content += "\n설명: "
                + uploaded.description().trim();
        }

        // ContentRef의 DB 문자열 길이 초과 방지
        if (content.length() > 240) {
            content = content.substring(0, 240);
        }

        // 올린 파일의 본문을 바로 읽어 둔다. (동기화를 기다리지 않고 미리보기·검색에 쓰도록. 동기화와 같은 형식)
        String body = uploadedBody(token, uploaded.id(), mime);
        if (!body.isBlank()) {
            content += DriveSyncAdapter.BODY_MARKER + body;
        }

        String link =
            uploaded.webViewLink() != null
                ? uploaded.webViewLink()
                : "https://drive.google.com/file/d/"
                + uploaded.id() + "/view";

        return contentRefService.upsertDriveFile(
            new ContentRefUpsert(
                workspaceId,
                null,
                PROVIDER,
                ContentType.FILE,
                uploaded.id(),
                folderId,
                null,
                uploaded.name() != null
                    ? uploaded.name()
                    : requestedName,
                content,
                link,
                createdAt,
                modifiedAt,
                null,
                null
            ), uploaded.fileSize()
        );
    }

    /** 올린 파일의 본문 글. 읽을 수 없는 형식이거나 실패하면 빈 글 (업로드는 그대로 성공시킨다) */
    private String uploadedBody(String token, String fileId, String mime) {
        if (token == null || !DriveTextExtractor.isSupported(mime)) {
            return "";
        }
        try {
            String body = textExtractor.extract(token, fileId, mime);
            return body == null ? "" : body;
        } catch (RuntimeException e) {
            log.warn("Drive 업로드 파일 본문 읽기 실패: fileId={}, error={}", fileId, e.getClass().getSimpleName());
            return "";
        }
    }

    /**
     * 16. Drive 변경 이벤트 전송.
     *
     * 기존 ToGather WorkspaceEventService를 재사용한다.
     */
    private void publishDriveChanged(
        Long workspaceId,
        String folderId
    ) {

        workspaceEventService.publish(
            workspaceId,
            PROVIDER.name(),
            folderId
        );
    }
}
