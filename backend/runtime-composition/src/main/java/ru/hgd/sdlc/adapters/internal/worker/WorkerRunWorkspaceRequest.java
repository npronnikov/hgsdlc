package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

record WorkerRunWorkspaceRequest(@JsonProperty("worker_id") String workerId,
                            @JsonProperty("incarnation_id") UUID incarnationId,
                            String path, @JsonProperty("item_id") UUID itemId, Long offset, NodeLogSource source,
                                @JsonProperty("review_head_sha") String reviewHeadSha) {
    static final String PATH = "/internal/worker/runs/{runId}/";
    static final String ROUTE_STATUS = "X-HGSDLC-Worker-Route";
    static final String STALE = "stale";

    WorkerRunWorkspaceRequest(Identity identity, String path) {
        this(identity.workerId(), identity.incarnationId(), path, null, null, null, null);
    }

    WorkerRunWorkspaceRequest(Identity identity, UUID itemId, Long offset, NodeLogSource source) {
        this(identity.workerId(), identity.incarnationId(), null, itemId, offset, source, null);
    }

    static WorkerRunWorkspaceRequest forGate(Identity identity, UUID gateId, String path, String reviewHeadSha) {
        return new WorkerRunWorkspaceRequest(identity.workerId(), identity.incarnationId(), path, gateId, null, null, reviewHeadSha);
    }

    record Download(@JsonProperty("worker_id") String workerId,
                    @JsonProperty("incarnation_id") UUID incarnationId,
                    @JsonProperty("gate_id") UUID gateId,
                    @JsonProperty(value = "expected_gate_version", required = true) long expectedGateVersion,
                    @JsonProperty("artifact_version_id") UUID artifactVersionId) {
        static final String OPERATION = "artifact-download";
        static final String ERROR = "X-HGSDLC-Artifact-Error";

        Download(Identity owner, UUID gateId, UUID artifactVersionId, long expectedGateVersion) {
            this(owner.workerId(), owner.incarnationId(), gateId, expectedGateVersion, artifactVersionId);
        }

        Download {
            if (gateId == null || artifactVersionId == null || expectedGateVersion < 0) {
                throw new ValidationException("Expected Gate and artifact version are required");
            }
        }
    }

    UUID requireItemId() {
        if (itemId == null) {
            throw new ValidationException("A Gate, artifact version or attempt ID is required");
        }
        return itemId;
    }

}
