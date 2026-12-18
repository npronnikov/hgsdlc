package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

@FunctionalInterface
public interface BenchmarkShutdownAdmission {
    /** Lock the exact draining worker with its current operator shutdown request. */
    boolean lockOperatorShutdown(Identity identity);
}
