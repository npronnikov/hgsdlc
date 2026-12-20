package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;

import java.util.List;
import java.util.UUID;

/** Records a successful native write. The transaction allocates one read revision per Run. */
public interface RunChangeRecorder {
    void record(UUID runId, RunChangeKind kind);
    void record(UUID runId, RunReadSection section);
    void recordPullRequests(UUID runId, List<RunPrStateView> observations);
    void clearPullRequests(UUID runId);
    void removed(UUID runId, UUID projectId);
}
