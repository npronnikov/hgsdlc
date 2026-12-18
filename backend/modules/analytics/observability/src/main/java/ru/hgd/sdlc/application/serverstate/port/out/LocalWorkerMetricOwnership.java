package ru.hgd.sdlc.application.serverstate.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

public interface LocalWorkerMetricOwnership {
    Identity identity();

    boolean lockRetentionLeader();
}
