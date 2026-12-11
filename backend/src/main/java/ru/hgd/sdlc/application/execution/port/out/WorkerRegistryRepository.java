package ru.hgd.sdlc.application.execution.port.out;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface WorkerRegistryRepository {
    String LEGACY_HISTORY_OWNER = "_internal.worker_v1_history";

    enum State {
        STARTING, READY, DRAINING, UNREACHABLE
    }

    record Identity(String workerId, UUID incarnationId) {
        public Identity {
            if (workerId == null || workerId.isBlank() || workerId.length() > 160) {
                throw new IllegalArgumentException("worker ID must contain between 1 and 160 characters");
            }
            Objects.requireNonNull(incarnationId, "worker incarnation");
        }
    }

    record Registration(Identity identity, URI endpoint, String workspaceRoot, String executionProfileKey,
                        int capacity, UUID workspaceBindingId) {
        public Registration(Identity identity, URI endpoint, String workspaceRoot, String executionProfileKey,
                int capacity) {
            this(identity, endpoint, workspaceRoot, executionProfileKey, capacity, null);
        }

        public Registration {
            Objects.requireNonNull(identity, "worker identity");
            Objects.requireNonNull(endpoint, "worker endpoint");
            if (!endpoint.isAbsolute() || endpoint.getHost() == null) {
                throw new IllegalArgumentException("worker endpoint must be an absolute URI with a host");
            }
            if (workspaceRoot == null || workspaceRoot.isBlank()) {
                throw new IllegalArgumentException("worker workspace root is required");
            }
            if (executionProfileKey == null || executionProfileKey.isBlank() || executionProfileKey.length() > 255) {
                throw new IllegalArgumentException("execution profile key must contain between 1 and 255 characters");
            }
            if (capacity < 0) {
                throw new IllegalArgumentException("worker capacity must be non-negative");
            }
        }
    }

    record Entry(Registration registration, State state, Instant lastHeartbeatAt, long settingsAppliedRevision,
                 boolean scheduleLeader, boolean catalogOwner, String settingsApplyJson) {}

    record Route(Identity identity, URI endpoint, State state) {}

    record Heartbeat(Identity identity, Instant observedAt) {}

    record OperatorShutdown(String requestedBy, Instant requestedAt, Instant completedAt) {
        public boolean completed() {
            return completedAt != null;
        }
    }

    /** Snapshot for addressing existing workers; does not participate in placement or take row locks. */
    List<Route> findRoutes();

    boolean insertStarting(Registration registration);

    /** The caller must already hold the exclusive workspace lease for the replacement. */
    boolean replaceStarting(Registration registration, UUID expectedIncarnationId);

    boolean recordSettingsApplied(Identity identity, long revision, int capacity);

    boolean recordSettingsApplyFailure(Identity identity, long revision);

    boolean markReady(Identity identity, long revision);

    boolean heartbeat(Identity identity, int capacity);

    /** Irreversibly fences this incarnation without changing the registered worker identity. */
    boolean quarantine(Identity identity);

    /** Fences the ordinary JVM/Pod shutdown against a simultaneous operator request. */
    boolean beginDrain(Identity identity);

    /** Stops placement for the addressed ready incarnation while it continues serving owned work. */
    boolean beginOperatorDrain(Identity identity);

    boolean requestOperatorShutdown(Identity identity, String actorId, Duration freshness);

    Optional<OperatorShutdown> findOperatorShutdown(Identity identity);

    /** Resumes a pending shutdown for a STARTING replacement after predecessor recovery. */
    boolean beginOperatorShutdown(Identity identity);

    /** Exclusively locks the draining incarnation with a pending operator request. */
    boolean lockOperatorShutdown(Identity identity);

    boolean completeOperatorShutdown(Identity identity);

    List<Heartbeat> findStaleHeartbeats(Duration timeout, String afterWorkerId, int limit);

    boolean markStale(Identity identity, Instant observedHeartbeat, Duration timeout);

    /** Takes a shared lock on the current incarnation before the caller locks or changes its Run. */
    boolean lockCurrentIncarnation(Identity identity);

    /** Locks the requested ready incarnations in the same order used for placement. */
    boolean lockReadyIncarnations(Set<Identity> identities);

    /** Locks the registry for placement in the caller's PostgreSQL READ COMMITTED transaction. */
    List<Identity> lockAssignableWorkers(String executionProfileKey, long settingsRevision, Duration timeout);

    /** Elects a fresh READY worker under the transaction's schedule leadership lock. */
    boolean electScheduleLeader(Identity identity, Duration timeout);

    /** Locks the role and the current leader row before the caller locks the protected records. */
    boolean lockScheduleLeader(Identity identity, Duration timeout);

    /** Serializes election and calendar acceptance before taking any registry row locks. */
    void lockScheduleLeadership();

    /** Rechecks readiness and freshness using the database clock with those locks already held. */
    boolean isCurrentScheduleLeader(Identity identity, Duration timeout);

    /** Initial claim only. The owner flag survives restarts, draining and missed heartbeats. */
    void claimCatalogOwner(Identity identity);

    /** Resolves the exact current incarnation only while the permanent owner can receive work. */
    Optional<Registration> findReadyCatalogOwner(Duration timeout);

    Optional<Entry> findByWorkerId(String workerId);
}
