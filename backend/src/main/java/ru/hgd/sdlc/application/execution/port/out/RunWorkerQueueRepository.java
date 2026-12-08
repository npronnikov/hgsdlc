package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface RunWorkerQueueRepository {
    record DueRun(UUID runId, Instant createdAt, int priority) {}

    record DispatchableRun(RunWork fence, Stage stage) {
        public enum Stage { CREATED, QUEUED, WAITING_PUBLISH, STOPPING }
    }

    Optional<String> findOwner(UUID runId);

    Optional<DispatchableRun> findDispatchable(Identity owner, UUID runId);

    List<DueRun> findDueOwned(String workerId, DueRun after, int limit);

    Map<String, Long> countReadyByWorker(Collection<String> workerIds);
}
