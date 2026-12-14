package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.UUID;

final class WorkerDebugContinuationRequest {
    static final String OPERATION_PATH = "debug-continuations/";
    static final String PATH = WorkerRunWorkspaceRequest.PATH + OPERATION_PATH;

    private WorkerDebugContinuationRequest() {}

    interface Destination {
        String workerId();
        UUID incarnationId();
    }

    record Options(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
                   @JsonProperty("node_id") String nodeId) implements Destination {
        Options(Identity identity, String nodeId) {
            this(identity.workerId(), identity.incarnationId(), nodeId);
        }
    }

    record Continue(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
                    @JsonProperty("checkpoint_node_execution_id") UUID checkpointExecutionId,
                    @JsonProperty("expected_draft_resource_version") Long expectedDraftVersion,
                    @JsonProperty("expected_run_resource_version") Long expectedRunVersion) implements Destination {
        Continue(Identity identity, UUID checkpointExecutionId, long expectedDraftVersion, long expectedRunVersion) {
            this(identity.workerId(), identity.incarnationId(), checkpointExecutionId, expectedDraftVersion, expectedRunVersion);
        }
    }

    record Retry(@JsonProperty("worker_id") String workerId, @JsonProperty("incarnation_id") UUID incarnationId,
                 @JsonProperty("operation_id") UUID operationId) implements Destination {
        Retry(Identity identity, UUID operationId) {
            this(identity.workerId(), identity.incarnationId(), operationId);
        }
    }
}
