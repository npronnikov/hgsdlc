package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.event.RunChangeKind;

import java.util.UUID;

/** Records a successful native write. The transaction allocates one read revision per Run. */
public interface RunChangeRecorder {
    void record(UUID runId, RunChangeKind kind);
    void removed(UUID runId, UUID projectId);
}
