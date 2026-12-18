package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.UUID;

public interface RunPrMergeTransitions {
    boolean completeOwnedMerge(RunWork work, List<String> repositories);

    boolean rejectOwnedMerge(RunWork work, List<String> rejectedAliases, int totalRepositories);

    RunEntity markPublishCompleted(UUID runId, String causeEventType, Object causePayload);

    RunEntity markPublishPrRejected(UUID runId, List<String> rejectedAliases, int totalRepositories);
}
