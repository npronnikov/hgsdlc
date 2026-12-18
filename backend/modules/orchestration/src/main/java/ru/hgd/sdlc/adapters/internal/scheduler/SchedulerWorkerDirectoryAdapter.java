package ru.hgd.sdlc.adapters.internal.scheduler;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerDirectory;

import java.util.List;

/** Exposes only Scheduler's target identity and readiness facts. */
public final class SchedulerWorkerDirectoryAdapter implements SchedulerWorkerDirectory {
    private final WorkerRegistryRepository registry;

    public SchedulerWorkerDirectoryAdapter(WorkerRegistryRepository registry) {
        this.registry = registry;
    }

    @Override
    public List<Worker> workers() {
        return registry.findRoutes().stream()
                .map(route -> new Worker(route.identity().workerId(), route.identity().incarnationId(),
                        route.state() == WorkerRegistryRepository.State.READY))
                .toList();
    }
}
