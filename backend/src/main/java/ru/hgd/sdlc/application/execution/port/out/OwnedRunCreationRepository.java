package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

public interface OwnedRunCreationRepository {
    void insertRun(RunEntity run, String workerId);

    void insertLaunchFile(UUID runId, int ordinal, String name, byte[] originalBytes);
}
