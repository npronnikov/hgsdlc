package ru.hgd.sdlc.application.execution.port.in;

import java.util.UUID;

public interface WorkerOperatorDrainUseCase {
    void request(String workerId, UUID incarnationId);
}
