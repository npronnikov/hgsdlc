package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.Set;
import java.util.UUID;

/** Current execution owner and transaction admission facts for a benchmark case. */
public interface BenchmarkCaseOwnership {
    Identity sourceOwner(UUID sourceRunId);
    void requireRunOwner(UUID runId, Identity identity);
    void lockOwners(Set<Identity> identities);
    void lockReadyWorker(String workerId);
    String requireReadyWorkspaceRoot(Identity identity);
}
