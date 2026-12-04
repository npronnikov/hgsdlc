package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record CrashRecoveryRequest(
        @JsonProperty("expected_run_version") Long expectedRunVersion,
        @JsonProperty("expected_execution_id") UUID expectedExecutionId,
        @JsonProperty("allow_uncertain_replay") boolean allowUncertainReplay,
        String reason
) {}
