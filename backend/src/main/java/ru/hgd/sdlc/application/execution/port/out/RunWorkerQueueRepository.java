package ru.hgd.sdlc.application.execution.port.out;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface RunWorkerQueueRepository {
    record DueRun(UUID runId, Instant createdAt, int priority) {}

    Optional<String> findOwner(UUID runId);

    List<DueRun> findDueOwned(String workerId, DueRun after, int limit);

    Map<String, Long> countReadyByWorker(Collection<String> workerIds);
}
