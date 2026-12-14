package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;

import java.util.UUID;

final class WorkerTakeoverRequest {
    private WorkerTakeoverRequest() {}

    record Start(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
            @JsonProperty("gate_id") UUID gateId, StartTakeoverCommand command) {}

    record Complete(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
            @JsonProperty("gate_id") UUID gateId, CompleteTakeoverCommand command) {}
}
