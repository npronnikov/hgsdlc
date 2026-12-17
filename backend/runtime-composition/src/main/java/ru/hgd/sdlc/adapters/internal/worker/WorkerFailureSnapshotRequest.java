package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.UUID;

record WorkerFailureSnapshotRequest(@JsonProperty("worker_id") String workerId,
                                    @JsonProperty("incarnation_id") UUID incarnationId,
                                    @JsonProperty("operation_id") UUID operationId,
                                    @JsonProperty("branch") String branch) {
    static final String OPERATION_PATH = "failure-snapshots/";
    static final String PATH = WorkerRunWorkspaceRequest.PATH + OPERATION_PATH;

    WorkerFailureSnapshotRequest(Identity identity, UUID operationId, String branch) {
        this(identity.workerId(), identity.incarnationId(), operationId, branch);
    }
}
