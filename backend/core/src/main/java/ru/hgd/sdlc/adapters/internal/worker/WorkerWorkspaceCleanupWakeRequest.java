package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

public record WorkerWorkspaceCleanupWakeRequest(@JsonProperty("worker_id") String workerId,
        @JsonProperty("incarnation_id") UUID incarnationId) {
    public static final String PATH = "/internal/worker/workspace-cleanup/wake";
    public static final String SCHEDULE_REFRESH_PATH = "/internal/worker/workspace-cleanup/schedule/refresh";

    boolean validTarget() {
        return workerId != null && !workerId.isBlank() && workerId.length() <= 160 && incarnationId != null;
    }
}
