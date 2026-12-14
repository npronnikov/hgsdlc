package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.List;
import java.util.UUID;

public interface ExternalGateDispatchRecoveryRepository {
    record InterruptedDispatch(UUID executionId, RunWork fence) {}

    List<InterruptedDispatch> findInterruptedDispatches(Identity worker, UUID afterExecutionId, int limit);

    /** The caller must hold the startup transition fence for this Run and attempt. */
    boolean markDeliveryUnknown(InterruptedDispatch interrupted);
}
