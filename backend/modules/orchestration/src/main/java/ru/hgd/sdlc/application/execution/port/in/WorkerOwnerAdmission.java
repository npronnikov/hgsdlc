package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.Set;

/** Transactional admission of identified Worker generations for owner-scoped operations. */
public interface WorkerOwnerAdmission {
    boolean lockReadyIncarnations(Set<Identity> identities);
    boolean lockCurrentReadyOrDraining(Identity owner);
}
