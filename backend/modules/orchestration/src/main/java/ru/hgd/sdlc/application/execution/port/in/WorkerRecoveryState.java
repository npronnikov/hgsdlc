package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Recovery;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblem;

import java.time.Duration;
import java.util.Optional;

/** Recovery state of a STARTING incarnation, used by the physical previous-writer fence. */
public interface WorkerRecoveryState {
    Optional<Recovery> findRecovery(Identity identity, Duration freshness);

    /** Publishes or clears a problem for the current STARTING incarnation. */
    boolean updateRecoveryProblem(Identity identity, RecoveryProblem problem);
}
