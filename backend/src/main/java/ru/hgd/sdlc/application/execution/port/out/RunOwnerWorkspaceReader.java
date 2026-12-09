package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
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
}
