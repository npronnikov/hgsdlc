package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface RunWorkspaceQueryUseCase {
    RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user);

    RunCodeTreeResult findRunCodeTree(UUID runId, String path, User user, String authorization);

    RunCodeChangesResult findRunCodeChanges(UUID runId, User user);

    RunCodeChangesResult findRunCodeChanges(UUID runId, User user, String authorization);

    RunFileDiffResult findRunFileDiff(UUID runId, String path, User user);

    RunFileDiffResult findRunFileDiff(UUID runId, String path, User user, String authorization);

    RunFileContentResult findRunFileContent(UUID runId, String path, User user);

    RunFileContentResult findRunFileContent(UUID runId, String path, User user, String authorization);

    RunRawFileResult findRunRawFile(UUID runId, String path, User user);

    RunRawFileResult findRunRawFile(UUID runId, String path, User user, String authorization);
}
