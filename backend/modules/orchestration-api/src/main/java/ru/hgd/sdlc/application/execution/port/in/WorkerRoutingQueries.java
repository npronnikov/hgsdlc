package ru.hgd.sdlc.application.execution.port.in;

import java.net.URI;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Read-only addresses of registered worker incarnations. */
public interface WorkerRoutingQueries {
    record WorkerIdentity(String workerId, UUID incarnationId) {
        public WorkerIdentity {
            if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
                throw new IllegalArgumentException("worker ID must contain between 1 and 160 characters");
            }
            Objects.requireNonNull(incarnationId, "worker incarnation");
        }
    }

    record WorkerRoute(WorkerIdentity identity, URI endpoint) {}

    Optional<WorkerRoute> findRoute(String workerId);

    void refreshAfterRouteMismatch(WorkerIdentity rejected);
}
