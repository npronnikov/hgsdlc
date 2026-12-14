package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

record WorkerRunFileEditRequest(@JsonProperty("worker_id") String workerId,
                                @JsonProperty("incarnation_id") UUID incarnationId,
                                String path, String content, @JsonProperty("base_hash") String baseHash) {}
