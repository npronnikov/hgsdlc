package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

public interface LocalWorkerRegistration {
    Identity identity();

    boolean acceptsWork();
}
