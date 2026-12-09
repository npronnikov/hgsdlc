package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;

import java.util.UUID;

public interface RunOwnerTreeReader {
    RunCodeTreeResult read(UUID runId, String path, String authorization);
}
