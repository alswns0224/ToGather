package com.togather.content.slack.service;

import com.togather.common.enums.Provider;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.access.ContentAccessService;
import com.togather.content.domain.ContentRef;
import com.togather.content.drive.service.DriveContentService;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.repository.ContentRefRepository;
import com.togather.content.service.ContentRefService;
import com.togather.content.service.TeamTokenResolver;
import com.togather.content.slack.client.SlackApiClient;
import com.togather.content.slack.client.SlackApiClient.SlackFileInfo;
import com.togather.content.slack.domain.SlackFileDriveCopy;
import com.togather.content.slack.repository.SlackFileDriveCopyRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Slack 앱에서 올린 첨부 파일을 ToGather Drive(Google Drive)에 저장한다.
 * Slack 메시지는 건드리지 않고, 저장 기록을 남겨 ToGather 화면에서 Drive 파일로 열 수 있게 한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SlackFileDriveService {

    static final long MAX_FILE_SIZE = 100L * 1024 * 1024;

    private final SlackContentService slackContentService;
    private final ContentAccessService contentAccess;
    private final ContentRefRepository contentRefRepository;
    private final ContentRefService contentRefService;
    private final TeamTokenResolver teamTokenResolver;
    private final SlackApiClient slackApiClient;
    private final DriveContentService driveContentService;
    private final SlackFileDriveCopyRepository copyRepository;

    /**
     * @param fileUrl  메시지 첨부의 Slack 파일 링크
     * @param folderId 저장할 Drive 폴더
     */
    public SavedFile saveToDrive(Long workspaceId, Long userId, String channelId, String messageTs,
                                 String fileUrl, String folderId) {
        if (folderId == null || folderId.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        slackContentService.checkLinkedChannel(workspaceId, channelId);
        contentAccess.requireTarget(workspaceId, userId, Provider.SLACK, channelId);
        ContentRef message = contentRefRepository.findByWorkspaceIdAndProviderAndOriginId(workspaceId,
                        Provider.SLACK, SlackMessageFormat.originId(channelId, messageTs))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        String content = message.isOriginDeleted() ? message.getSnapshot() : message.getContent();
        // 이 메시지에 붙은 Slack 파일만 저장할 수 있다.
        SlackMessageFormat.Attachment attachment = SlackMessageFormat.parse(content).attachments().stream()
                .filter(a -> fileUrl != null && fileUrl.equals(a.url()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND));
        String slackFileId = SlackMessageFormat.slackFileId(attachment.url());
        if (slackFileId == null) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        // 이미 저장했고 그 Drive 파일이 남아 있으면 다시 올리지 않는다.
        Optional<SlackFileDriveCopy> existing = copyRepository.findByWorkspaceIdAndSlackFileId(workspaceId, slackFileId);
        if (existing.isPresent()
                && contentRefService.driveFileStatus(workspaceId, existing.get().getDriveFileId()) == null) {
            return new SavedFile(existing.get().getDriveFileId(), attachment.name(), true);
        }

        String token = teamTokenResolver.tokenFor(workspaceId, Provider.SLACK, channelId, userId);
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("togather-slack-file-", ".tmp");
            SlackFileInfo info = slackApiClient.downloadFile(token, slackFileId, tempFile, MAX_FILE_SIZE);
            String name = info.name() != null && !info.name().isBlank() ? info.name() : attachment.name();
            ContentRefDTO uploaded = driveContentService.uploadFile(workspaceId, userId, folderId, name,
                    info.mimetype(), tempFile);
            if (uploaded.externalId() == null) {
                throw new BusinessException(ErrorCode.EXTERNAL_API_ERROR);
            }
            record(workspaceId, slackFileId, uploaded.externalId(), userId, existing);
            log.info("Slack 파일을 Drive에 저장: workspaceId={}, contentRefId={}", workspaceId, uploaded.contentRefId());
            return new SavedFile(uploaded.externalId(), uploaded.title() != null ? uploaded.title() : name, false);
        } catch (IOException e) {
            log.warn("Slack 파일 임시 저장 실패: {}", e.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.EXTERNAL_API_ERROR);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // 임시 파일은 OS가 정리한다.
                }
            }
        }
    }

    private void record(Long workspaceId, String slackFileId, String driveFileId, Long userId,
                        Optional<SlackFileDriveCopy> existing) {
        LocalDateTime now = LocalDateTime.now(SlackApiClient.ZONE);
        if (existing.isPresent()) {
            SlackFileDriveCopy copy = existing.get();
            copy.replace(driveFileId, userId, now);
            copyRepository.save(copy);
            return;
        }
        try {
            copyRepository.save(new SlackFileDriveCopy(workspaceId, slackFileId, driveFileId, userId, now));
        } catch (DataIntegrityViolationException e) {
            // 같은 파일을 동시에 저장한 경우. 먼저 남은 기록을 쓴다.
            log.info("Slack 파일 저장 기록이 이미 있음: workspaceId={}", workspaceId);
        }
    }

    /** @param alreadySaved 이미 저장돼 있어 새로 올리지 않았는지 */
    public record SavedFile(String driveFileId, String name, boolean alreadySaved) {
    }
}
