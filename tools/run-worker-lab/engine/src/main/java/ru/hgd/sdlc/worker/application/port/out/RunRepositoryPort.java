package ru.hgd.sdlc.worker.application.port.out;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import ru.hgd.sdlc.worker.domain.LabRunEntity;
import ru.hgd.sdlc.worker.domain.WorkerInstance.Assignment;

public interface RunRepositoryPort extends RunPlacementRepositoryPort {
    record QueueEntry(UUID id, OffsetDateTime queuedAt) {}

    record RepositorySource(String alias, String sourceRef, String baseSha) {}

    LabRunEntity get(UUID id);

    LabRunEntity lock(UUID id);

    List<LabRunEntity> recent(UUID projectId, String createdBy, String status, String search, int limit, long offset);

    List<QueueEntry> queue(String worker, QueueEntry after);

    List<UUID> ids(String worker, LabRunEntity.Status status);

    List<UUID> abandonedCreated(long staleMs);

    boolean matches(LabRunEntity run, Assignment expected);

    List<UUID> projectsWithReadyWaiters();

    void pinBase(UUID id, String alias, String sha);

    void stopping(UUID id);

    void enqueueGate(UUID id);

    void enqueueRetry(UUID id);

    void enqueuePublication(UUID id);

    void markReady(UUID id);

    void applyContinuation(UUID id, String context, LabRunEntity.Position position);

    void createAttempt(LabRunEntity run, UUID attempt, UUID tick, UUID session);

    void resumeAttempt(UUID attempt, UUID tick);

    void markRunning(UUID id, UUID attempt, UUID sharedSession);

    boolean hasPermit(UUID attempt, UUID tick);

    void setAttemptState(UUID attempt, String status);

    void advanceToAdjacentAi(UUID id);

    void markWaitingPublish(UUID id);

    void markWaitingGate(UUID id, UUID gate, UUID attempt);

    boolean authorizeEffect(UUID id, String alias, String wanted, String previous);

    void confirmEffect(UUID id, String alias);

    boolean allEffectsConfirmed(UUID id);

    void complete(UUID id);

    void setOutcome(UUID id, LabRunEntity.Status status, String error);

    void cancel(UUID id);

    void cancelWaiting(UUID id);

    void transfer(UUID id, String owner);

    UUID session(UUID attempt);

    List<RepositorySource> repositorySources(UUID id);

    LabRunEntity.Effect effect(UUID id, String alias);
}
