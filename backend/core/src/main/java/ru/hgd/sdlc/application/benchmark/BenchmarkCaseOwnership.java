package ru.hgd.sdlc.application.benchmark;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

import java.util.Set;
import java.util.UUID;

/** Shared owner selection and admission checks for benchmark cases. */
@Conditional(WorkerExecutionMode.V2Schema.class)
public class BenchmarkCaseOwnership {
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;

    public BenchmarkCaseOwnership(WorkerRegistryRepository registry, RunWorkerQueueRepository queue) {
        this.registry = registry;
        this.queue = queue;
    }

    Identity sourceOwner(UUID sourceRunId) {
        return queue.findOwner(sourceRunId).flatMap(registry::findByWorkerId)
                .filter(row -> row.state() == State.READY)
                .map(row -> row.registration().identity())
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
    }

    void requireRunOwner(UUID runId, Identity identity) {
        if (queue.findOwner(runId).filter(identity.workerId()::equals).isEmpty()) {
            throw unavailable();
        }
    }

    void lockOwners(Set<Identity> identities) {
        if (!registry.lockReadyIncarnations(identities)) {
            throw unavailable();
        }
    }

    void lockReadyWorker(String workerId) {
        var identity = registry.findByWorkerId(workerId)
                .filter(row -> row.state() == State.READY)
                .map(row -> row.registration().identity())
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
        lockOwners(Set.of(identity));
    }

    Entry requireReadyRegistration(Identity identity) {
        return registry.findByWorkerId(identity.workerId())
                .filter(row -> row.state() == State.READY && row.registration().identity().equals(identity))
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
    }

    private static RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
    }
}
