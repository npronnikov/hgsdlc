package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

public record RunCheckoutPlan(
        @JsonProperty("schema_version") int schemaVersion,
        @JsonProperty("run_id") UUID runId,
        @JsonProperty("worker_id") String workerId,
        @JsonProperty("base_shas") Map<String, String> baseShas
) {
    public RunCheckoutPlan {
        baseShas = Collections.unmodifiableMap(new TreeMap<>(baseShas));
    }
}
