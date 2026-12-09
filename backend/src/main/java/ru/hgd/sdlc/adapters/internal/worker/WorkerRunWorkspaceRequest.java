package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.NodeLogSource;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

record WorkerRunWorkspaceRequest(@JsonProperty("worker_id") String workerId,
                            @JsonProperty("incarnation_id") UUID incarnationId,
                            String path, @JsonProperty("item_id") UUID itemId, Long offset, NodeLogSource source) {
    static final String PATH = "/internal/worker/runs/{runId}/";
    static final String ROUTE_STATUS = "X-HGSDLC-Worker-Route";
    static final String STALE = "stale";

    WorkerRunWorkspaceRequest(Identity identity, String path) {
        this(identity.workerId(), identity.incarnationId(), path, null, null, null);
    }

    WorkerRunWorkspaceRequest(Identity identity, UUID itemId, Long offset, NodeLogSource source) {
        this(identity.workerId(), identity.incarnationId(), null, itemId, offset, source);
    }

    UUID requireItemId() {
        if (itemId == null) {
            throw new ValidationException("An artifact version or attempt ID is required");
        }
        return itemId;
    }

    Identity identity() {
        return new Identity(workerId, incarnationId);
    }
}
