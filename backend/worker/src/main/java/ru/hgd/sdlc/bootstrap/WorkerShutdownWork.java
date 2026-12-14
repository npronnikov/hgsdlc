package ru.hgd.sdlc.bootstrap;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.domain.execution.RunStopReason;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

final class WorkerShutdownWork {
    private static final int PAGE_SIZE = 100;

    private final RunWorkerQueueRepository queue;
    private final OwnedRunStopService stops;
    private final OwnedRunDispatcher dispatcher;
    private final OwnedBenchmarkShutdownRepository benchmarks;
    private final WorkerRunProcesses processes;
    private final AcpProcessLifecyclePort acp;
    private final WorkerRegistryRepository registry;
    private final TransactionTemplate transactions;

    WorkerShutdownWork(RunWorkerQueueRepository queue, OwnedRunStopService stops, OwnedRunDispatcher dispatcher,
            OwnedBenchmarkShutdownRepository benchmarks, WorkerRunProcesses processes, AcpProcessLifecyclePort acp,
            WorkerRegistryRepository registry, PlatformTransactionManager transactions) {
        this.queue = queue;
        this.stops = stops;
        this.dispatcher = dispatcher;
        this.benchmarks = benchmarks;
        this.processes = processes;
        this.acp = acp;
        this.registry = registry;
        this.transactions = new TransactionTemplate(transactions);
    }

    boolean stopRemainingWork(Identity owner, String actorId, Duration timeout) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        boolean runsRemain = requestRunStops(owner, actorId);
        for (var item : benchmarks.findReadyToCancel(owner, PAGE_SIZE)) {
            Duration stopTimeout = WorkerRuntimeLifecycle.PROCESS_STOP_TIMEOUT;
            if (deadline - System.nanoTime() < stopTimeout.toNanos() || !processes.stopRun(item.id(), stopTimeout)) {
                return false;
            }
            acp.stop(item.id(), RunStopReason.WORKER_OPERATOR_SHUTDOWN.message());
            acp.releaseBenchmarkSlot(item.id());
            benchmarks.cancel(owner, item);
        }
        return !runsRemain && !benchmarks.hasActiveCases(owner);
    }

    boolean completeWhenIdle(Identity owner) {
        return Boolean.TRUE.equals(transactions.execute(status -> registry.lockOperatorShutdown(owner)
                && queue.findOperatorShutdownRuns(owner, null, 1).isEmpty()
                && !benchmarks.hasActiveCases(owner)
                && registry.completeOperatorShutdown(owner)));
    }

    private boolean requestRunStops(Identity owner, String actorId) {
        UUID cursor = null;
        boolean runsRemain = false;
        while (true) {
            var runs = queue.findOperatorShutdownRuns(owner, cursor, PAGE_SIZE);
            for (var run : runs) {
                UUID runId = run.fence().runId();
                if (!run.status().isStoppingOrCancelled()) {
                    stops.requestOperatorStop(owner, runId, actorId);
                }
                dispatcher.wake(owner, runId);
                runsRemain = true;
            }
            if (runs.size() < PAGE_SIZE) {
                return runsRemain;
            }
            cursor = runs.getLast().fence().runId();
        }
    }
}
