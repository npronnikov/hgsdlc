package ru.hgd.sdlc.lab.runtime;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateResolutionService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

@Service
@Slf4j
public class RunWorkerApplicationService implements SchedulingConfigurer {
    private static final String REQUEST_STOP = """
            UPDATE runs SET status='STOPPING', stop_requested_by=?, stop_requested_at=clock_timestamp(),
                            resource_version=resource_version+1
            """;
    private static final String RUNS_TO_STOP = "(status NOT IN ('COMPLETED','FAILED','CANCELLED') OR acp_process_pid IS NOT NULL)";
    private static final String PENDING_EXTERNAL_CALLBACK = """
            FROM external_gate_execution e
            WHERE e.run_id=r.id AND e.node_id=r.current_node_id AND e.callback_result_json IS NOT NULL
                AND e.status IN ('DISPATCH_PENDING','DISPATCHING','WAITING','DELIVERY_UNKNOWN')
            """;

    private final WorkerRegistryService registry;
    private final ClusterSettingsService clusterSettings;
    private final ClusterRoleService clusterRoles;
    private final WorkerWorkspaceService workspace;
    private final ClusterGateService gates;
    private final ExternalGateResolutionService externalGates;
    private final WorkerTestControls controls;
    private final RunStateTxService transitions;
    private final RunStepService steps;
    private final RunPublishService publish;
    private final AcpProcessLifecyclePort acp;
    private final AcpProcessGroups processGroups;
    private final WorkspacePurgeService workspacePurge;
    private final ExecutionRunRepository runs;
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final RunLockTrace locks;
    private final ThreadPoolTaskExecutor pool;
    private final String secret;
    private final Duration heartbeatInterval;
    private final Duration queuePollInterval;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).build();
    private final ConcurrentHashMap<UUID, LocalTask> inFlight = new ConcurrentHashMap<>();
    private final ExecutorService control = Executors.newSingleThreadExecutor();

    public RunWorkerApplicationService(WorkerRegistryService registry, ClusterSettingsService clusterSettings, ClusterRoleService clusterRoles, WorkerWorkspaceService workspace,
                                       ClusterGateService gates, ExternalGateResolutionService externalGates,
                                       WorkerTestControls controls, RunStateTxService transitions,
                                       RunStepService steps, RunPublishService publish, AcpProcessLifecyclePort acp,
                                       AcpProcessGroups processGroups, WorkspacePurgeService workspacePurge,
                                       ExecutionRunRepository runs, JdbcTemplate db, TransactionTemplate transactions, RunLockTrace locks,
                                       @Qualifier("applicationTaskExecutor") ThreadPoolTaskExecutor pool,
                                       @Value("${lab.worker.secret}") String secret,
                                       @Value("${runtime.worker.heartbeat-interval:${lab.worker.poll-ms:60s}}") Duration heartbeatInterval,
                                       @Value("${runtime.worker.queue-poll-interval:${lab.worker.poll-ms:30s}}") Duration queuePollInterval) {
        this.registry = registry;
        this.clusterSettings = clusterSettings;
        this.clusterRoles = clusterRoles;
        this.workspace = workspace;
        this.gates = gates;
        this.externalGates = externalGates;
        this.controls = controls;
        this.transitions = transitions;
        this.steps = steps;
        this.publish = publish;
        this.acp = acp;
        this.processGroups = processGroups;
        this.workspacePurge = workspacePurge;
        this.runs = runs;
        this.db = db;
        this.transactions = transactions;
        this.locks = locks;
        this.pool = pool;
        this.secret = secret;
        this.heartbeatInterval = heartbeatInterval;
        this.queuePollInterval = queuePollInterval;
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        registry.register();
        clusterRoles.initialize();
        clusterSettings.reconcile();
        processGroups.reconcilePreviousGenerations();
        for (UUID id : db.queryForList("SELECT id FROM runs WHERE worker_id=?", UUID.class, registry.workerId())) {
            reconcile(get(id));
        }
        registry.ready();
        discover();
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(this::refreshHeartbeat, heartbeatInterval);
        registrar.addFixedDelayTask(this::discover, queuePollInterval);
    }

    private void refreshHeartbeat() {
        if (registry.isReady() && !controls.disabled(WorkerTestControls.Point.HEARTBEAT, registry.incarnation())) {
            clusterSettings.reconcile();
            registry.heartbeat();
        }
    }

    void discover() {
        workspacePurge.requestDrain();
        if (!registry.isRegisteredReady()) return;
        for (UUID id : db.queryForList("""
                SELECT r.id FROM runs r WHERE worker_id=? AND (status IN ('STOPPING','CREATED','QUEUED','RUNNING')
                    OR (status='WAITING_PUBLISH' AND publish_status IN ('PENDING','RUNNING'))
                    OR (status='WAITING_EXTERNAL_GATE' AND EXISTS (SELECT 1 %s)))
                ORDER BY CASE status WHEN 'STOPPING' THEN 0 ELSE 1 END, created_at LIMIT 100
                """.formatted(PENDING_EXTERNAL_CALLBACK), UUID.class, registry.workerId())) {
            localWake(id);
        }
    }

    /** Called after the admitting transaction commits. The timer also reads the durable queue. */
    public void wake(UUID id) {
        if (controls.disabled(WorkerTestControls.Point.WAKE, id)) {
            registry.traceExistingRun(id, "wake_dropped", "Test barrier discarded the post-commit wake; timer remains active");
            return;
        }
        RunEntity run = runs.findById(id).orElse(null);
        if (run == null || run.getWorkerId() == null) return;
        if (registry.workerId().equals(run.getWorkerId())) {
            localWake(id);
            return;
        }
        URI endpoint = endpoint(run.getWorkerId());
        if (endpoint == null) return;
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/api/lab/internal/wake/" + id))
                .header("X-Lab-Worker-Secret", secret).timeout(Duration.ofSeconds(2))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).whenComplete((reply, failure) ->
                registry.traceExistingRun(id, failure == null && reply.statusCode() == 202 ? "wake_delivered" : "wake_unavailable",
                        "worker_id=" + run.getWorkerId() + " assignment_version=" + run.getAssignmentVersion()));
    }

    URI endpoint(String worker) {
        return db.queryForList("SELECT endpoint FROM run_workers WHERE worker_id=? AND ready", String.class, worker)
                .stream().map(URI::create).filter(uri -> "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                        && uri.getPort() > 0).findFirst().orElse(null);
    }

    void localWake(UUID id) {
        if (!registry.isReady()) return;
        RunEntity run = runs.findById(id).orElse(null);
        if (!owns(run)) return;
        if (run.getStatus() == RunStatus.CREATED && run.getLaunchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
                && !Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM benchmark_run_cases WHERE candidate_run_id=? AND status IN ('RUNNING','ASSISTANCE_REQUIRED'))",
                Boolean.class, id))) return;
        if (run.getStatus() == RunStatus.STOPPING) {
            LocalTask task = inFlight.computeIfAbsent(id, ignored -> new LocalTask(run.getAssignmentVersion()));
            if (task.cancel()) control.execute(() -> finishStop(id, task));
            return;
        }
        if (!switch (run.getStatus()) {
            case CREATED, QUEUED, RUNNING, WAITING_PUBLISH, WAITING_EXTERNAL_GATE -> true;
            default -> false;
        }) return;
        if (pool.getActiveCount() >= pool.getMaxPoolSize()) return;
        LocalTask task = new LocalTask(run.getAssignmentVersion());
        if (inFlight.putIfAbsent(id, task) != null) return;
        try {
            pool.execute(() -> drive(id, task));
        } catch (RejectedExecutionException rejected) {
            inFlight.remove(id, task);
        }
    }

    private void drive(UUID id, LocalTask task) {
        if (!task.enter()) return;
        try {
            RunEntity run = get(id);
            if (!owns(run) || run.getAssignmentVersion() != task.assignmentVersion) return;
            if (run.getStatus() == RunStatus.CREATED) {
                if (!workspace.prepare(run)) return;
                run = get(id);
            }
            if (run.getPendingGateId() != null && run.getStatus() == RunStatus.QUEUED) {
                workspace.requireReady(run);
                gates.apply(run);
                run = get(id);
            }
            if (run.getStatus() == RunStatus.QUEUED) {
                workspace.requireReady(run);
                if (steps.isAiPosition(run)) {
                    steps.processRunStep(id);
                    return;
                }
                if (!transitions.markRunResumed(id, run.getDebugContinuationEpoch(), run.getResourceVersion(), run.getCurrentNodeId())) return;
                run = get(id);
            }
            if (run.getStatus() == RunStatus.RUNNING) {
                workspace.requireReady(run);
                steps.processRunStep(id);
            } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
                workspace.requireReady(run);
                publish.publishRun(id);
            } else if (run.getStatus() == RunStatus.WAITING_EXTERNAL_GATE) {
                applyExternalCallback(run);
            }
        } catch (RuntimeException failure) {
            RunEntity current = get(id);
            if (owns(current) && current.getAssignmentVersion() == task.assignmentVersion
                    && current.getStatus() != RunStatus.STOPPING) {
                log.warn("Worker {} failed executing run {}: {}", registry.workerId(), id, failure.getMessage());
                if (current.getStatus() == RunStatus.CREATED) {
                    transitions.failRun(id, "CHECKOUT_FAILED", failure.getMessage());
                } else if (current.getStatus() == RunStatus.RUNNING) {
                    transitions.markRunCrashed(id, "worker_execution_failed");
                }
            }
        } finally {
            task.exit();
            Thread.interrupted();
            if (!task.cancelled) inFlight.remove(id, task);
        }
    }

    private void applyExternalCallback(RunEntity run) {
        UUID id = run.getId();
        var executions = db.queryForList("""
                SELECT callback.id FROM runs r
                CROSS JOIN LATERAL (SELECT e.id %s ORDER BY e.started_at DESC LIMIT 1) callback
                WHERE r.id=? AND r.worker_id=? AND r.status='WAITING_EXTERNAL_GATE'
                """.formatted(PENDING_EXTERNAL_CALLBACK), UUID.class, id, registry.workerId());
        if (executions.isEmpty()) return;
        UUID executionId = executions.getFirst();
        workspace.requireReady(run);
        controls.hit(WorkerTestControls.Point.BEFORE_EXTERNAL_CALLBACK, id);
        registry.trace(id, "external_gate_callback_applying", "execution_id=" + executionId);
        externalGates.resolveAcceptedCallback(executionId);
    }

    public RunEntity requestStop(UUID id, String actor) {
        transactions.executeWithoutResult(status -> {
            var locked = db.queryForList("SELECT id FROM runs WHERE id=? FOR UPDATE", UUID.class, id);
            if (!locked.isEmpty()) locks.acquired("FOR UPDATE", "runs", id);
            db.update(REQUEST_STOP + """
                    WHERE id=? AND status IN ('CREATED','QUEUED','RUNNING','WAITING_GATE','HUMAN_TAKEOVER',
                                              'WAITING_EXTERNAL_GATE','WAITING_PUBLISH','CRASHED','PUBLISH_FAILED')
                    """, actor, id);
        });
        RunEntity accepted = get(id);
        wake(id);
        return accepted;
    }

    void requestStopsForReset() {
        db.update(REQUEST_STOP + "WHERE status<>'STOPPING' AND " + RUNS_TO_STOP, "lab-reset");
    }

    boolean hasRunsToStop() {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM runs WHERE " + RUNS_TO_STOP + ")", Boolean.class));
    }

    public RunEntity recover(UUID id, Supplier<RunEntity> restore) {
        RunEntity run = get(id);
        if (!owns(run) || run.getStatus() != RunStatus.CRASHED) throw new ConflictException("Run is not crashed on this worker");
        LocalTask task = new LocalTask(run.getAssignmentVersion());
        if (inFlight.putIfAbsent(id, task) != null) throw new ConflictException("Run is already executing or stopping");
        if (!task.enter()) throw new ConflictException("Run is stopping");
        try {
            if (!cleanupOrphan(run)) throw new ConflictException("Prior process cleanup is not confirmed");
            workspace.requireReady(run);
            return restore.get();
        } finally {
            task.exit();
            if (!task.cancelled) inFlight.remove(id, task);
        }
    }

    private void finishStop(UUID id, LocalTask task) {
        try {
            acp.stop(id, "stop accepted on PostgreSQL");
            if (!task.hasExited()) {
                task.retryCleanup();
                return;
            }
            RunEntity run = get(id);
            if (owns(run) && run.getAssignmentVersion() == task.assignmentVersion && run.getStatus() == RunStatus.STOPPING) {
                if (!cleanupOrphan(run)) {
                    task.retryCleanup();
                    return;
                }
                transitions.cancelRun(id, run.getStopRequestedBy());
            }
            inFlight.remove(id, task);
        } catch (RuntimeException failure) {
            task.retryCleanup();
            log.warn("Stop cleanup pending for {}: {}", id, failure.getMessage());
        }
    }

    private void reconcile(RunEntity run) {
        if (!cleanupOrphan(run)) throw new ConflictException("Cannot confirm prior ACP process has stopped for " + run.getId());
        if (run.getStatus() == RunStatus.RUNNING) {
            transitions.markRunCrashed(run.getId(), "worker_incarnation_changed");
        } else if (run.getStatus() == RunStatus.WAITING_PUBLISH) {
            publish.markInterruptedPublishFailed(run.getId());
        }
    }

    private boolean cleanupOrphan(RunEntity run) {
        processGroups.stopRun(run.getId());
        if (run.getAcpProcessPid() == null) return true;
        var result = acp.cleanupOrphan(run.getId(), run.getAcpProcessPid(), run.getAcpProcessStartedAt(), run.getAcpProcessCommand(),
                run.getStatus().isTerminal() || run.getStatus() == RunStatus.STOPPING ? AcpProcessStatus.STOPPED : AcpProcessStatus.SUSPENDED);
        return result == AcpProcessLifecyclePort.CleanupResult.CLEANED
                || ProcessHandle.of(run.getAcpProcessPid()).filter(ProcessHandle::isAlive).isEmpty();
    }

    public boolean owns(RunEntity run) {
        return run != null && registry.workerId().equals(run.getWorkerId());
    }

    private RunEntity get(UUID id) {
        return runs.findById(id).orElseThrow(() -> new NotFoundException("Run not found"));
    }

    @PreDestroy
    void shutdown() {
        inFlight.values().forEach(LocalTask::cancel);
        control.shutdownNow();
    }

    private static final class LocalTask {
        private final long assignmentVersion;
        private volatile boolean cancelled;
        private boolean cleaning;
        private Thread thread;

        LocalTask(long assignmentVersion) { this.assignmentVersion = assignmentVersion; }
        synchronized boolean enter() {
            if (cancelled) return false;
            thread = Thread.currentThread();
            return true;
        }
        synchronized void exit() { thread = null; }
        synchronized boolean hasExited() { return thread == null; }
        synchronized void retryCleanup() { cleaning = false; }
        synchronized boolean cancel() {
            if (!cancelled && thread != null) thread.interrupt();
            cancelled = true;
            if (cleaning) return false;
            cleaning = true;
            return true;
        }
    }
}
