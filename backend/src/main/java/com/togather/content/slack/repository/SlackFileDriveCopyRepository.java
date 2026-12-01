package com.togather.content.slack.repository;

import com.togather.content.slack.domain.SlackFileDriveCopy;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SlackFileDriveCopyRepository extends JpaRepository<SlackFileDriveCopy, Long> {

    Optional<SlackFileDriveCopy> findByWorkspaceIdAndSlackFileId(Long workspaceId, String slackFileId);

    List<SlackFileDriveCopy> findAllByWorkspaceIdAndSlackFileIdIn(Long workspaceId, Collection<String> slackFileIds);
}
