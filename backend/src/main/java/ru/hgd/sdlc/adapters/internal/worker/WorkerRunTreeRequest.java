package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.UUID;

record WorkerRunTreeRequest(@JsonProperty("worker_id") String workerId,
                            @JsonProperty("incarnation_id") UUID incarnationId,
                            String path) {
    static final String PATH = "/internal/worker/runs/{runId}/tree";
    static final String ROUTE_STATUS = "X-HGSDLC-Worker-Route";
    static final String STALE = "stale";

    Identity identity() {
        return new Identity(workerId, incarnationId);
    }
}
