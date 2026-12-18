package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;

import java.util.UUID;

/** Reads the local Run workspace after the caller has checked access. */
public interface LocalRunCodeReader {
    RunCodeTreeResult listTree(UUID runId, String path);

    RunCodeChangesResult listChanges(UUID runId);

    RunFileDiffResult buildFileDiff(UUID runId, String path);

    RunFileContentResult readFile(UUID runId, String path);

    RunRawFileResult readRawFile(UUID runId, String path);
}
