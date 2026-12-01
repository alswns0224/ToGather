package com.togather.content.slack.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.togather.common.enums.ContentType;
import com.togather.common.enums.Provider;
import com.togather.common.exception.BusinessException;
import com.togather.common.exception.ErrorCode;
import com.togather.content.drive.service.DriveContentService;
import com.togather.content.dto.ContentRefDTO;
import com.togather.content.slack.client.SlackApiClient;
import com.togather.content.slack.client.SlackApiClient.AuthInfo;
import com.togather.content.slack.client.SlackApiClient.HistoryPage;
import com.togather.content.slack.client.SlackApiClient.SlackFile;
import com.togather.content.slack.client.SlackApiClient.SlackFileInfo;
import com.togather.content.slack.client.SlackApiClient.SlackMessage;
import com.togather.content.slack.client.SlackApiClient.SlackUser;
import com.togather.content.slack.dto.SlackAttachmentResponse;
import com.togather.content.slack.service.SlackFileDriveService.SavedFile;
import com.togather.integration.service.IntegrationService;
import com.togather.sync.service.SyncAdapter.SyncContext;
import com.togather.support.IntegrationTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Slack 앱에서 올린 첨부 파일을 ToGather Drive에 저장 */
class SlackFileDriveServiceTest extends IntegrationTestSupport {

    private static final String TOKEN = "xoxp-test";
    private static final LocalDateTime AT = LocalDateTime.now(SlackApiClient.ZONE).minusHours(1).withNano(0);
    private static final String TS = SlackApiClient.toTs(AT);
    private static final String FILE_URL = "https://team.slack.com/files/U1/F0ABC123/report.pdf";

    @MockitoBean
    private SlackApiClient slackApiClient;
    @MockitoBean
    private IntegrationService integrationService;
    @MockitoBean
    private DriveContentService driveContentService;

    @Autowired
    private SlackSyncAdapter slackSyncAdapter;
    @Autowired
    private SlackContentService slackContentService;
    @Autowired
    private SlackFileDriveService slackFileDriveService;

    private Long userId;
    private Long workspaceId;

    @BeforeEach
    void setUp() {
        userId = createUser("철준", "cj@test.com");
        workspaceId = createWorkspace(userId);
        when(integrationService.getConnectionTargets(workspaceId, Provider.SLACK)).thenReturn(List.of("C1"));
        when(integrationService.getAccessToken(eq(workspaceId), any(), eq(Provider.SLACK))).thenReturn(TOKEN);
        when(integrationService.findAccessToken(eq(workspaceId), any(), eq(Provider.SLACK)))
                .thenReturn(Optional.of(TOKEN));
        when(slackApiClient.getChannelName(TOKEN, "C1")).thenReturn("general");
        when(slackApiClient.authTest(TOKEN)).thenReturn(new AuthInfo("T1", "U1", "https://team.slack.com/"));
        when(slackApiClient.getUser(TOKEN, "U1")).thenReturn(new SlackUser("U1", "철준", "cj@test.com"));
        SlackMessage message = new SlackMessage(TS, null, "U1", "자료 올려요", 0, null, AT, null,
                List.of(new SlackFile("report.pdf", FILE_URL, "application/pdf"),
                        new SlackFile("drive.txt", "https://drive.google.com/file/d/X/view", null)),
                null);
        when(slackApiClient.getHistory(eq(TOKEN), eq("C1"), any(), anyInt()))
                .thenReturn(new HistoryPage(List.of(message), false));
        slackSyncAdapter.sync(new SyncContext(workspaceId, "C1", null, null, userId));

        when(slackApiClient.downloadFile(eq(TOKEN), eq("F0ABC123"), any(Path.class), anyLong()))
                .thenAnswer(inv -> {
                    Files.writeString(inv.getArgument(2, Path.class), "pdf");
                    return new SlackFileInfo("report.pdf", "application/pdf");
                });
        when(driveContentService.uploadFile(eq(workspaceId), eq(userId), eq("folder1"), eq("report.pdf"),
                eq("application/pdf"), any(Path.class)))
                .thenReturn(new ContentRefDTO(1L, Provider.GOOGLE_DRIVE, ContentType.FILE, "D1", "report.pdf",
                        null, null, "pdf", AT, 0, false));
    }

    @Test
    void Slack_파일을_Drive에_저장하고_메시지_첨부에_저장한_파일을_붙인다() {
        SavedFile saved = slackFileDriveService.saveToDrive(workspaceId, userId, "C1", TS, FILE_URL, "folder1");

        assertThat(saved.driveFileId()).isEqualTo("D1");
        assertThat(saved.alreadySaved()).isFalse();
        List<SlackAttachmentResponse> attachments = slackContentService
                .getChannelMessages(workspaceId, userId, "C1", PageRequest.of(0, 20)).items().getFirst().attachments();
        assertThat(attachments).extracting(SlackAttachmentResponse::slackFileId).containsExactly("F0ABC123", null);
        assertThat(attachments).extracting(SlackAttachmentResponse::driveFileId).containsExactly("D1", null);
    }

    @Test
    void 이미_저장한_파일은_다시_올리지_않는다() {
        slackFileDriveService.saveToDrive(workspaceId, userId, "C1", TS, FILE_URL, "folder1");
        SavedFile again = slackFileDriveService.saveToDrive(workspaceId, userId, "C1", TS, FILE_URL, "folder1");

        assertThat(again.alreadySaved()).isTrue();
        assertThat(again.driveFileId()).isEqualTo("D1");
        verify(slackApiClient, times(1)).downloadFile(any(), any(), any(), anyLong());
    }

    @Test
    void 메시지에_없는_파일이나_Slack_파일이_아닌_첨부는_저장할_수_없다() {
        assertThatThrownBy(() -> slackFileDriveService.saveToDrive(workspaceId, userId, "C1", TS,
                "https://team.slack.com/files/U1/F0OTHER/x.pdf", "folder1"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.RESOURCE_NOT_FOUND);
        assertThatThrownBy(() -> slackFileDriveService.saveToDrive(workspaceId, userId, "C1", TS,
                "https://drive.google.com/file/d/X/view", "folder1"))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(ErrorCode.INVALID_INPUT);
        verify(slackApiClient, never()).downloadFile(any(), any(), any(), anyLong());
    }

    @Test
    void Slack_파일_링크에서_파일_ID를_꺼낸다() {
        assertThat(SlackMessageFormat.slackFileId(FILE_URL)).isEqualTo("F0ABC123");
        assertThat(SlackMessageFormat.slackFileId("https://myteam.slack.com/files/U07AB/F07XYZ")).isEqualTo("F07XYZ");
        assertThat(SlackMessageFormat.slackFileId("https://evil.com/files/U1/F1/x")).isNull();
        assertThat(SlackMessageFormat.slackFileId(null)).isNull();
    }
}
