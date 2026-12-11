package ru.hgd.sdlc.adapters.plugin.shared;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Job;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceCleanupQueue.Kind;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.CatalogMirrorCleanupAccess;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/** Consumes durable requests on the process that exclusively holds the registered owner's volume. */
public final class WorkerWorkspaceCleanupExecutor {
    private static final Logger log = LoggerFactory.getLogger(WorkerWorkspaceCleanupExecutor.class);
    private static final int BATCH_SIZE = 32;
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(10);

    private final WorkspaceCleanupQueue queue;
    private final WorkerRegistrationSession session;
    private final WorkerRegistryRepository registry;
    private final WorkerWorkspaceLease lease;
    private final WorkerRunProcesses processes;
    private final CatalogMirrorCleanupAccess mirror;
    private final Path volume;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final WorkspaceCleanupFilesystem filesystem = new WorkspaceCleanupFilesystem();
    private Job cursor;

    public WorkerWorkspaceCleanupExecutor(WorkspaceCleanupQueue queue, WorkerRegistrationSession session,
            WorkerRegistryRepository registry, WorkerWorkspaceLease lease, WorkerRunProcesses processes,
            CatalogMirrorCleanupAccess mirror, Path volume, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this(queue, session, registry, lease, processes, volume, jdbc, transactions, Objects.requireNonNull(mirror));
    }

    public static WorkerWorkspaceCleanupExecutor forAssistantConversations(WorkspaceCleanupQueue queue,
            WorkerRegistrationSession session, WorkerRegistryRepository registry, WorkerWorkspaceLease lease,
            WorkerRunProcesses processes, Path volume, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new WorkerWorkspaceCleanupExecutor(queue, session, registry, lease, processes, volume, jdbc, transactions, null);
    }

    private WorkerWorkspaceCleanupExecutor(WorkspaceCleanupQueue queue, WorkerRegistrationSession session,
            WorkerRegistryRepository registry, WorkerWorkspaceLease lease, WorkerRunProcesses processes,
            Path volume, JdbcTemplate jdbc, PlatformTransactionManager transactions, CatalogMirrorCleanupAccess mirror) {
        this.queue = queue;
        this.session = session;
        this.registry = registry;
        this.lease = lease;
        this.processes = processes;
        this.mirror = mirror;
        this.volume = volume;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
    }

    @Scheduled(fixedDelayString = "${hgsdlc.worker.cleanup-poll-interval:PT30S}")
    public synchronized void poll() {
        if (!session.canAccessOwnedWorkspace() || !processes.previousWritersGone()) {
            return;
        }
        String workerId = session.identity().workerId();
        var jobs = mirror != null ? queue.pending(workerId, cursor, BATCH_SIZE)
                : queue.pendingForKind(workerId, Kind.ASSISTANT_CONVERSATION, cursor, BATCH_SIZE);
        for (Job job : jobs) {
            if (Thread.currentThread().isInterrupted()) {
                return;
            }
            consume(job);
            cursor = job;
        }
        if (jobs.size() < BATCH_SIZE) {
            cursor = null;
        }
    }

    private void consume(Job job) {
        if (!session.identity().workerId().equals(job.workerId())) {
            return;
        }
        try {
            Target target = target(job);
            if (job.kind() == Kind.CATALOG_MIRROR) {
                try (var lock = mirror.tryAcquireCleanup(session.identity(), job.path()).orElse(null)) {
                    if (lock != null) {
                        deleteUnderActivityPermit(job, target);
                    } else {
                        fail(job, "Catalog mirror is busy or referenced");
                    }
                }
            } else {
                deleteUnderActivityPermit(job, target);
            }
        } catch (RejectedCleanup failure) {
            fail(job, failure.getMessage());
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException failure) {
            fail(job, "Cleanup could not verify or remove the target (" + failure.getClass().getSimpleName() + ")");
            log.debug("Workspace cleanup deferred for worker {} and kind {}", job.workerId(), job.kind(), failure);
        }
    }

    private void deleteUnderActivityPermit(Job job, Target target) throws IOException, InterruptedException {
        try (var permit = processes.activities().tryBeginCleanupWithProcessRecovery(target.activity())) {
            if (permit == null) {
                throw new RejectedCleanup("Workspace still has admitted writers");
            }
            delete(job, target);
        }
    }

    private void delete(Job job, Target target) throws IOException, InterruptedException {
        if (!lease.verifyMountedVolume()) {
            throw new RejectedCleanup("Worker workspace mount no longer matches the held lease");
        }
        if (!currentJob(job)) {
            return;
        }
        if (sourceExists(job.kind(), target.sourceId())) {
            throw new RejectedCleanup("Cleanup source is still active");
        }
        if (!processes.stopCleanupProcesses(target.activity(), STOP_TIMEOUT)) {
            throw new RejectedCleanup("Target process exit has not been confirmed");
        }
        if (!processes.previousWritersGone() || !currentJob(job)) {
            return;
        }
        filesystem.delete(lease, volume, job.path(), job.kind() == Kind.BENCHMARK_EVIDENCE);
        transaction.executeWithoutResult(status -> {
            if (lockCurrentOwner()) {
                queue.complete(job);
            }
        });
    }

    private boolean currentJob(Job expected) {
        if (!session.canAccessOwnedWorkspace()) {
            return false;
        }
        return Boolean.TRUE.equals(transaction.execute(status ->
                lockCurrentOwner() && queue.find(expected).filter(expected::equals).isPresent()));
    }

    private boolean lockCurrentOwner() {
        var identity = session.identity();
        if (!registry.lockCurrentIncarnation(identity)) {
            return false;
        }
        return registry.findByWorkerId(identity.workerId()).filter(entry ->
                entry.registration().identity().equals(identity)
                        && Objects.equals(entry.registration().workspaceRoot(), volume.toString())
                        && (entry.state() == State.READY || entry.state() == State.DRAINING)).isPresent();
    }

    private void fail(Job job, String reason) {
        try {
            transaction.executeWithoutResult(status -> {
                if (lockCurrentOwner()) {
                    queue.recordError(job, reason);
                }
            });
        } catch (RuntimeException failure) {
            log.warn("Cannot save cleanup status for worker {} and kind {}", job.workerId(), job.kind(), failure);
        }
    }

    private boolean sourceExists(Kind kind, UUID id) {
        return switch (kind) {
            case RUN -> exists("SELECT EXISTS (SELECT 1 FROM runs WHERE id = ?)", id);
            case BENCHMARK_EVIDENCE -> exists("SELECT EXISTS (SELECT 1 FROM benchmark_run_cases WHERE id = ?)", id);
            case ASSISTANT_CONVERSATION -> exists("""
                    SELECT EXISTS (SELECT 1 FROM assistant_conversations WHERE id = ? AND deleted_at IS NULL)
                    """, id);
            case CATALOG_MIRROR -> false;
        };
    }

    private boolean exists(String sql, UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, id));
    }

    private Target target(Job job) throws RejectedCleanup {
        Target target;
        String key = job.targetKey();
        try {
            target = switch (job.kind()) {
                case RUN -> {
                    var id = canonicalId(key);
                    yield new Target(id, id, volume.resolve(key));
                }
                case ASSISTANT_CONVERSATION -> {
                    var id = canonicalId(key);
                    yield new Target(id, AssistantAcpSessionStore.conversationActivityId(id),
                            volume.resolve("assistant").resolve(key));
                }
                case BENCHMARK_EVIDENCE -> benchmarkTarget(key);
                case CATALOG_MIRROR -> {
                    if (!key.matches("[0-9a-f]{1,8}")) {
                        throw new IllegalArgumentException("Invalid mirror key");
                    }
                    var activity = CatalogMirrorCleanupAccess.ACTIVITY_ID;
                    yield new Target(null, activity, volume.resolve(".catalog-repo").resolve(key));
                }
            };
        } catch (IllegalArgumentException invalid) {
            throw new RejectedCleanup("Cleanup target key is invalid");
        }
        if (!job.path().equals(target.path())) {
            throw new RejectedCleanup("Cleanup path does not match the canonical target");
        }
        return target;
    }

    private Target benchmarkTarget(String key) {
        String[] parts = key.split("/", -1);
        if (parts.length != 3 || !parts[2].matches("[1-9][0-9]{0,9}")) {
            throw new IllegalArgumentException("Invalid evidence key");
        }
        var run = canonicalId(parts[0]);
        var benchmarkCase = canonicalId(parts[1]);
        var ordinal = Integer.parseInt(parts[2]);
        return new Target(benchmarkCase, benchmarkCase,
                volume.resolve("benchmark-evidence").resolve(run.toString()).resolve("case-" + ordinal));
    }

    private static UUID canonicalId(String value) {
        var id = UUID.fromString(value);
        if (!id.toString().equals(value)) {
            throw new IllegalArgumentException("Invalid cleanup ID");
        }
        return id;
    }

    private record Target(UUID sourceId, UUID activity, Path path) {}

    private static final class RejectedCleanup extends IOException {
        RejectedCleanup(String message) {
            super(message);
        }
    }
}
