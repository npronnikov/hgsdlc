package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.Optional;
import java.util.UUID;

/** Read the current owner-fenced Run before accessing its worker workspace. */
public interface OwnedRunWorkspaceQueries {
    Optional<OwnedRun> findOwnedRun(Identity owner, UUID runId);
}
