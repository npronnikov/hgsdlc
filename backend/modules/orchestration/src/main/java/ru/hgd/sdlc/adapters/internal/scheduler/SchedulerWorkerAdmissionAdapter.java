package ru.hgd.sdlc.adapters.internal.scheduler;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.scheduling.SchedulerWorkerAdmission;

import java.util.Set;
import java.util.UUID;

public final class SchedulerWorkerAdmissionAdapter implements SchedulerWorkerAdmission {
    private final WorkerRegistryRepository registry;

    public SchedulerWorkerAdmissionAdapter(WorkerRegistryRepository registry) {
        this.registry = registry;
    }

    @Override
    public boolean lockReady(String workerId, UUID incarnationId) {
        return registry.lockReadyIncarnations(Set.of(new WorkerRegistryRepository.Identity(workerId, incarnationId)));
    }
}
