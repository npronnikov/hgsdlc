package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.BenchmarkSourceOwnerAccess;

import java.util.Set;
import java.util.UUID;

/** Adapts the Orchestration owner contract to Evaluation. */
public class BenchmarkCaseOwnershipAdapter implements BenchmarkCaseOwnership {
    private final BenchmarkSourceOwnerAccess access;

    public BenchmarkCaseOwnershipAdapter(BenchmarkSourceOwnerAccess access) {
        this.access = access;
    }

    @Override public Identity sourceOwner(UUID sourceRunId) { return access.sourceOwner(sourceRunId); }
    @Override public void requireRunOwner(UUID runId, Identity identity) { access.requireRunOwner(runId, identity); }
    @Override public void lockOwners(Set<Identity> identities) { access.lockOwners(identities); }
    @Override public void lockReadyWorker(String workerId) { access.lockReadyWorker(workerId); }
    @Override public String requireReadyWorkspaceRoot(Identity identity) { return access.requireReadyWorkspaceRoot(identity); }
}
