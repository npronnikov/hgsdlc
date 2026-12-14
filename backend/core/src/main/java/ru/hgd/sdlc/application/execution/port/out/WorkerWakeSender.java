package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;

import java.util.UUID;

public interface WorkerWakeSender {
    enum Outcome { DELIVERED, STALE_INCARNATION, UNAVAILABLE }

    Outcome send(Route destination, UUID runId);
}
