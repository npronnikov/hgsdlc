package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;

import java.util.UUID;

public interface LocalNodeLogReader {
    NodeLogResult readNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source);
}
