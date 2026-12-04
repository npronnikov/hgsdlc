package ru.hgd.sdlc.worker.application.port.in;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;

public interface WorkerLifecyclePort {
    record WorkerStatus(String workerId, UUID incarnation, int occupied) {}

    void start(URI address, UUID volumeId) throws IOException;

    void stop();

    WorkerStatus status();
}
