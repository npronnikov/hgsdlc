package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

/** Current registration with the transaction-scoped incarnation fence used by owner workspace cleanup. */
public interface WorkerIncarnationGuard extends WorkerRegistrationQueries {
    /** Takes a shared lock on the current incarnation before the caller locks or changes its Run. */
    boolean lockCurrentIncarnation(Identity identity);
}
