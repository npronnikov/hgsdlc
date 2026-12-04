package ru.hgd.sdlc.worker.application.port.out;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.domain.WorkerPool;

/** Persists placement state and its events inside the caller's transaction. */
public interface RunPlacementRepositoryPort {
    record CreateRequest(CreateRunCommand command, String actor, Instant receivedAt, Instant validatedAt) {}

    record WorkerSelection(String owner, WorkerPool pool, long heartbeatTimeoutMs, Instant selectedAt) {}

    boolean lockProject(UUID project);

    boolean activeInProject(UUID project);

    Optional<UUID> firstProjectWaiter(UUID project);

    void saveNewRun(UUID id, CreateRequest request, String owner, String workerId, UUID incarnation);

    boolean admitWaiting(UUID id, String owner);

    void recordWorkerSelection(UUID id, WorkerSelection selection, boolean afterProjectWait, String workerId, UUID incarnation);

    void event(UUID id, String workerId, UUID incarnation, String event, String detail);
}
