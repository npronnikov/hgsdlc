package ru.hgd.sdlc.worker.domain;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

public record LabRunEntity(UUID id, UUID projectId, long resourceVersion, String createdBy, Instant createdAt,
                           String workerId, long assignmentVersion, Status status, Position position,
                           SessionMode sessionMode, String feature, Flow flow, boolean workspaceReady,
                           UUID attemptId, UUID sharedSession, UUID gateId,
                           String context, UUID retryOf, String error) {
    public enum Status {
        WAITING_PROJECT, CREATED, QUEUED, RUNNING, WAITING_GATE, WAITING_PUBLISH, PUBLISH_FAILED,
        STOPPING, CANCELLED, CRASHED, FAILED, COMPLETED;

        public boolean mayStop() {
            return switch (this) {
                case WAITING_PROJECT, CREATED, QUEUED, RUNNING, WAITING_GATE, WAITING_PUBLISH, PUBLISH_FAILED, CRASHED -> true;
                default -> false;
            };
        }
    }

    public record Effect(String wanted, String previous, String state) {}

    public enum Flow {
        STANDARD("run-worker-lab"),
        FOLLOWUP("run-worker-lab-followup");

        private final String canonicalName;

        Flow(String canonicalName) {
            this.canonicalName = canonicalName;
        }

        public String canonicalName() { return canonicalName; }

        public static Flow fromCanonicalName(String name) {
            if (name == null) return STANDARD;
            return Arrays.stream(values())
                    .filter(flow -> flow.canonicalName.equals(name))
                    .findFirst()
                    .orElseThrow(() -> new LabException(400, "Unknown lab Flow: " + name));
        }
    }

    public enum Position { AI1, AI_FOLLOWUP, AI2, COMMAND, PUBLISH }
    public enum SessionMode { SHARED_RUN_SESSION, ISOLATED_ATTEMPT_SESSIONS }
}
