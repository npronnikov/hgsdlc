package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRecoveryPort;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Periodically advances interrupted reservations on this worker's verified volume. */
public class FailureSnapshotOwnerRecovery {
    private static final Logger log = LoggerFactory.getLogger(FailureSnapshotOwnerRecovery.class);
    private static final int PAGE_SIZE = 25;

    private final WorkerRegistrationSession session;
    private final Supplier<OptionalLong> settingsRevision;
    private final FailureSnapshotRepository operations;
    private final RunWorkerQueueRepository queue;
    private final RunActivityRegistry activities;
    private final FailureSnapshotRecoveryPort snapshots;
    private UUID cursor;

    public FailureSnapshotOwnerRecovery(WorkerRegistrationSession session, Supplier<OptionalLong> settingsRevision,
            FailureSnapshotRepository operations, RunWorkerQueueRepository queue, RunActivityRegistry activities,
            FailureSnapshotRecoveryPort snapshots) {
        this.session = session;
        this.settingsRevision = settingsRevision;
        this.operations = operations;
        this.queue = queue;
        this.activities = activities;
        this.snapshots = snapshots;
    }

    public void recover() {
        if (!session.acceptsWork()) {
            return;
        }
        var revision = settingsRevision.get();
        if (revision.isEmpty()) {
            return;
        }
        var pending = operations.findPendingOwned(session.identity(), revision.getAsLong(), cursor, PAGE_SIZE);
        cursor = pending.size() == PAGE_SIZE ? pending.getLast().getId() : null;
        BooleanSupplier mayContinue = () -> session.acceptsWork() && settingsRevision.get().equals(revision);
        for (var operation : pending) {
            if (!mayContinue.getAsBoolean()) {
                return;
            }
            recoverOperation(operation, mayContinue);
        }
    }

    private void recoverOperation(FailureSnapshotOperationEntity operation, BooleanSupplier mayContinue) {
        var runId = operation.getRunId();
        var owner = queue.findOwnedRun(session.identity(), runId).filter(run -> run.status() == RunStatus.FAILED);
        if (owner.isEmpty()) {
            return;
        }
        try (var writer = activities.enterWriter(runId)) {
            snapshots.recoverInterrupted(owner.get(), operation.getId(), operation.getResourceVersion(), mayContinue);
        } catch (ConflictException | RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException changed) {
            log.debug("Interrupted failure snapshot {} changed during recovery", operation.getId());
        } catch (RuntimeException failure) {
            log.warn("Deferred recovery of interrupted failure snapshot {} ({})", operation.getId(),
                    failure.getClass().getSimpleName());
        }
    }
}
