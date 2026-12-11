package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;

import java.util.UUID;
import java.util.function.BooleanSupplier;

public interface FailureSnapshotRecoveryPort {
    void recoverInterrupted(OwnedRun owner, UUID operationId, long expectedVersion, BooleanSupplier acceptsWork);
}
