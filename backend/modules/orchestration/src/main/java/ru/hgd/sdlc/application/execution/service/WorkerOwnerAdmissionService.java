package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.in.WorkerOwnerAdmission;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;

import java.util.Set;

@Component
public class WorkerOwnerAdmissionService implements WorkerOwnerAdmission {
    private final WorkerRegistryRepository registry;

    public WorkerOwnerAdmissionService(WorkerRegistryRepository registry) {
        this.registry = registry;
    }

    @Override public boolean lockReadyIncarnations(Set<Identity> identities) {
        return registry.lockReadyIncarnations(identities);
    }

    @Override public boolean lockCurrentReadyOrDraining(Identity owner) {
        return registry.lockCurrentIncarnation(owner) && registry.findByWorkerId(owner.workerId())
                .filter(row -> row.state() == State.READY || row.state() == State.DRAINING).isPresent();
    }
}
