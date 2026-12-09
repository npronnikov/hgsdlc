package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.ArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;

import java.util.UUID;

public interface RunOwnerWorkspaceReader {
    RunCodeTreeResult readTree(UUID runId, String path, String authorization);

    RunCodeChangesResult readChanges(UUID runId, String authorization);

    RunFileDiffResult readDiff(UUID runId, String path, String authorization);

    RunFileContentResult readFile(UUID runId, String path, String authorization);

    RunRawFileResult readRawFile(UUID runId, String path, String authorization);

    ArtifactContentResult readArtifact(UUID runId, UUID versionId, String authorization);

    NodeLogResult readNodeLog(UUID runId, UUID attemptId, long offset, NodeLogSource source, String authorization);
}
