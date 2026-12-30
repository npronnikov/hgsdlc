package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.result.NodeLogResult;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;

import java.io.IOException;
import java.util.UUID;

public interface LocalNodeLogReader {
    int WINDOW_BYTES = 3 * 1024 * 1024;

    record Window(long start, long size, boolean running, boolean oversizedEvent,
                  String fileId, boolean hasStderr, BlockReader reader) {}

    @FunctionalInterface
    interface BlockReader {
        NodeLogResult read(long offset) throws IOException;
    }

    Window openWindow(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source) throws IOException;

    NodeLogResult readNodeLog(UUID runId, UUID nodeExecutionId, long offset, NodeLogSource source);
}
