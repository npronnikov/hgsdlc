package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record WorkerWakeRequest(@JsonProperty("worker_id") String workerId,
                         @JsonProperty("incarnation_id") UUID incarnationId) {
    public static final String PATH = "/internal/worker/runs/{runId}/wake";
}
