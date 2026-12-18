package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;

import java.util.Set;
import java.util.UUID;

/** Shared owner selection and admission checks for benchmark cases. */
@Component
public class BenchmarkSourceOwnerAccess {
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;

    public BenchmarkSourceOwnerAccess(WorkerRegistryRepository registry, RunWorkerQueueRepository queue) {
        this.registry = registry;
        this.queue = queue;
    }

    public Identity sourceOwner(UUID sourceRunId) {
        return queue.findOwner(sourceRunId).flatMap(registry::findByWorkerId)
                .filter(row -> row.state() == State.READY)
                .map(row -> row.registration().identity())
                .orElseThrow(BenchmarkSourceOwnerAccess::unavailable);
    }

    public void requireRunOwner(UUID runId, Identity identity) {
        if (queue.findOwner(runId).filter(identity.workerId()::equals).isEmpty()) {
            throw unavailable();
        }
    }

    public void lockOwners(Set<Identity> identities) {
        if (!registry.lockReadyIncarnations(identities)) {
            throw unavailable();
        }
    }

    public void lockReadyWorker(String workerId) {
        var identity = registry.findByWorkerId(workerId)
                .filter(row -> row.state() == State.READY)
                .map(row -> row.registration().identity())
                .orElseThrow(BenchmarkSourceOwnerAccess::unavailable);
        lockOwners(Set.of(identity));
    }

    public String requireReadyWorkspaceRoot(Identity identity) {
        return registry.findByWorkerId(identity.workerId())
                .filter(row -> row.state() == State.READY && row.registration().identity().equals(identity))
                .map(row -> row.registration().workspaceRoot())
                .orElseThrow(BenchmarkSourceOwnerAccess::unavailable);
    }

    public boolean lockOperatorShutdown(Identity identity) {
        return registry.lockOperatorShutdown(identity);
    }

    private static RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
    }
}
