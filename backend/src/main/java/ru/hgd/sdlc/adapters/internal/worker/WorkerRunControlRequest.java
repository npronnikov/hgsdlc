package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

record WorkerRunControlRequest(@JsonProperty("worker_id") String workerId,
                             @JsonProperty("incarnation_id") UUID incarnationId,
                             @JsonProperty("expected_run_version") Long expectedRunVersion) {}
