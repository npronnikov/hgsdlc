package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.dao.OptimisticLockingFailureException;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState.ProcessState;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

@Component
public class AcpProcessManager implements AcpProcessLifecyclePort {
    private static final Logger log = LoggerFactory.getLogger(AcpProcessManager.class);
    private static final int MODEL_PROBE_LIMIT = 1;
    /** Грейс TERM→SIGKILL: в проде 2s, в тестах короче (свойство hgsdlc.acp.termination-grace). */
    private final Duration processTerminationWait;
    private static final Duration PROCESS_IDENTITY_START_TOLERANCE = Duration.ofSeconds(5);

    private final AcpProcessSettings settings;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkerRunProcessState runState;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AcpProcessLauncher processLauncher;
    private final ConcurrentHashMap<UUID, AcpRunProcess> processes = new ConcurrentHashMap<>();
    // Never reuse a workspace after an unconfirmed stop, even if the parent PID died.
    private final Map<UUID, RuntimeException> unconfirmedStops = new java.util.HashMap<>();
    private enum Consumer { RUN, BENCHMARK, ASSISTANT, MODEL_PROBE }
    // Reservations include starting processes. Assistant/probe owners retain their reservation
    // until their external process is stopped; Runs transfer it into the process registry.
    private final Map<UUID, Consumer> reservations = new java.util.HashMap<>();
    private final java.util.Set<UUID> startingRuns = new java.util.HashSet<>();
    private final java.util.Set<UUID> benchmarkProcesses = new java.util.HashSet<>();
    private final java.util.Set<UUID> judgeOwners = new java.util.HashSet<>();
    private final java.util.Set<UUID> pendingJudgeReleases = new java.util.HashSet<>();
    private enum RunProcessOwner { CONTINUATION, GATE_ASK }
    private final Map<UUID, RunProcessOwner> runProcessOwners = new java.util.HashMap<>();
    private OwnedAcpProcessState ownedProcessState;
    private boolean benchmarkJudgePending;
    private volatile boolean shuttingDown;

    @Autowired
    public AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            WorkerRunProcessState runState,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AcpProcessLauncher processLauncher,
            @org.springframework.beans.factory.annotation.Value("${hgsdlc.acp.termination-grace:2s}")
            Duration processTerminationWait
    ) {
        this.processTerminationWait = processTerminationWait;
        this.settings = settings;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runState = runState;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.processLauncher = processLauncher;
    }

    AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            WorkerRunProcessState runState,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher
    ) {
        this(
                settings,
                runWorkspacePaths,
                runState,
                objectMapper,
                eventPublisher,
                new AcpProcessLauncher(settings, objectMapper),
                Duration.ofSeconds(2)
        );
    }

    public AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            WorkerRunProcessState runState,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AcpProcessLauncher processLauncher
    ) {
        this(settings, runWorkspacePaths, runState, objectMapper, eventPublisher,
                processLauncher, Duration.ofSeconds(2));
    }

    AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            WorkerRunProcessState runState,
            ObjectMapper objectMapper
    ) {
        this(settings, runWorkspacePaths, runState, objectMapper, event -> {
        });
    }

    @Autowired
    void setOwnedProcessState(OwnedAcpProcessState ownedProcessState) {
        this.ownedProcessState = ownedProcessState;
    }

    public AcpRunProcess ensureRunProcess(AcpRunLaunch run, String codingAgent) {
        return ensureRunProcess(run, codingAgent, List.of(), Map.of(), "", null);
    }

    ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses.Task beginTask() {
        return processLauncher.beginTask();
    }

    synchronized boolean hasUnconfirmedProcesses(UUID owner) {
        return unconfirmedStops.containsKey(owner) || processLauncher.hasUnconfirmedProcesses(owner);
    }

    // stderrDumpPath: when a fresh spawn fails, the process's stderr tail is written
    // there before rethrowing — the connection dies with the failure, so the caller
    // can no longer reach the buffer.
    public AcpRunProcess ensureRunProcess(
            AcpRunLaunch run,
            String codingAgent,
            List<String> additionalCliArgs,
            Map<String, String> environment,
            String mcpConfigFingerprint,
            Path stderrDumpPath
    ) {
        UUID runId = run.id();
        requireRunAdmission(runId);
        String fingerprint = TextUtil.trimToNull(mcpConfigFingerprint) == null ? "" : mcpConfigFingerprint;
        Consumer consumer = run.launchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
                ? Consumer.BENCHMARK : Consumer.RUN;
        try (var writer = processLauncher.enterWriter(runId)) {
            var existing = reserveOrReuseRunProcess(runId, codingAgent, fingerprint, consumer);
            if (existing != null) {
                return existing;
            }
            return startReservedRunProcess(run, codingAgent, additionalCliArgs, environment, fingerprint,
                    stderrDumpPath, consumer);
        }
    }

    private void requireRunAdmission(UUID runId) {
        var status = runState.find(runId).map(WorkerRunProcessState.RunState::status).orElse(null);
        if (status != null && status.isStoppingOrCancelled()) {
            throw new AcpRuntimeException("RUN_CANCELLED", "Run cancelled by user");
        }
        if (shuttingDown) {
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "ACP runtime is shutting down");
        }
    }

    private synchronized AcpRunProcess reserveOrReuseRunProcess(UUID runId, String codingAgent, String fingerprint,
            Consumer consumer) {
        awaitRunStartup(runId);
        requireRunAdmission(runId);
        if (unconfirmedStops.containsKey(runId)) throw unconfirmedStops.get(runId);
        AcpRunProcess existing = processes.get(runId);
        if (existing != null && existing.process().isAlive()) {
            boolean sameMcp = existing.mcpConfigFingerprint().equals(fingerprint);
            if (processLauncher.managedWorker() != null
                    && (!sameMcp || !existing.codingAgent().equals(TextUtil.normalize(codingAgent)))) {
                throw new AcpRuntimeException("ACP_SECTION_CONFIGURATION_CHANGED",
                        "The ACP process configuration cannot change inside an AI section");
            }
            if (!sameMcp) {
                removeAndDestroy(runId, AcpProcessStatus.STOPPED, "MCP configuration changed");
            } else {
                existing.mark(AcpProcessStatus.IDLE, Instant.now());
                persistProcessState(runId, existing, AcpProcessStatus.IDLE, existing.process().pid());
                return existing;
            }
        } else if (existing != null && processLauncher.hasManagedGroup(existing.process())) {
            removeAndDestroy(runId, AcpProcessStatus.STOPPED, "previous ACP leader exited");
        }
        processes.remove(runId);
        if (judgeOwners.contains(runId)) reservations.put(runId, Consumer.BENCHMARK);
        try {
            reserveSlot(runId, consumer);
        } catch (AcpProcessLimitReachedException ex) {
            Map<String, Object> details = new java.util.HashMap<>(ex.getDetails());
            details.put("run_id", runId.toString());
            details.put("coding_agent", codingAgent);
            throw new AcpProcessLimitReachedException(ex.getMessage(), details);
        }
        startingRuns.add(runId);
        return null;
    }

    private AcpRunProcess startReservedRunProcess(AcpRunLaunch run, String codingAgent, List<String> additionalCliArgs,
            Map<String, String> environment, String fingerprint, Path stderrDumpPath, Consumer consumer) {
        UUID runId = run.id();
        AcpProcessLauncher.StartedAcpProcess started = null;
        AcpRunProcess candidate = null;
        Path workspaceRoot = null;
        try {
            workspaceRoot = runWorkspacePaths.resolveRunRoot(run.workspaceRoot(), run.id()).toAbsolutePath().normalize();
            started = processLauncher.start(codingAgent, workspaceRoot, runId, additionalCliArgs, environment, stderrDumpPath);
            candidate = createTrackedProcess(runId, codingAgent, fingerprint, workspaceRoot, started);
            requireRunAdmission(runId);
            writeProcessMarker(candidate);
            persistProcessState(runId, candidate, AcpProcessStatus.IDLE, started.process().pid());
            synchronized (this) {
                registerStartedProcess(candidate, consumer);
            }
            return candidate;
        } catch (IOException | RuntimeException failure) {
            if (failure instanceof AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                var tracked = createTrackedProcess(runId, codingAgent, fingerprint, workspaceRoot, pending.started());
                retainUnconfirmedProcess(tracked, consumer, pending);
                throw pending;
            }
            try {
                cleanupFailedSpawn(started, stderrDumpPath);
            } catch (RuntimeException unconfirmed) {
                if (candidate != null) {
                    retainUnconfirmedProcess(candidate, consumer, unconfirmed);
                }
                unconfirmed.addSuppressed(failure);
                throw unconfirmed;
            }
            synchronized (this) {
                benchmarkProcesses.remove(runId);
                if (judgeOwners.contains(runId)) reservations.put(runId, Consumer.BENCHMARK);
                else reservations.remove(runId);
            }
            if (failure instanceof AcpRuntimeException acpFailure) {
                throw acpFailure;
            }
            String step = failure instanceof IOException ? "persist ACP process state" : "initialize ACP process";
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to " + step + ": " + failure.getMessage());
        } finally {
            synchronized (this) {
                startingRuns.remove(runId);
                notifyAll();
            }
        }
    }

    private AcpRunProcess createTrackedProcess(UUID runId, String codingAgent, String fingerprint, Path workspaceRoot,
            AcpProcessLauncher.StartedAcpProcess started) {
        return new AcpRunProcess(runId, TextUtil.normalize(codingAgent), started.command(), started.process(),
                started.connection(), workspaceRoot, started.startedAt(), fingerprint,
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now()));
    }

    private synchronized void retainUnconfirmedProcess(AcpRunProcess process, Consumer consumer,
            RuntimeException failure) {
        registerStartedProcess(process, consumer);
        unconfirmedStops.put(process.runId(), failure);
    }

    private void registerStartedProcess(AcpRunProcess process, Consumer consumer) {
        UUID runId = process.runId();
        processes.put(runId, process);
        if (runProcessOwners.get(runId) != RunProcessOwner.CONTINUATION) reservations.remove(runId);
        if (consumer == Consumer.BENCHMARK) benchmarkProcesses.add(runId);
        else benchmarkProcesses.remove(runId);
        processLauncher.afterTaskExit(process.process(), () -> stopPreparedProcess(process, "execution task completed"));
    }

    // The caller holds the manager monitor. Only operations on the same Run wait for its handshake.
    private void awaitRunStartup(UUID runId) {
        try {
            while (startingRuns.contains(runId)) {
                wait();
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new AcpRuntimeException("RUN_CANCELLED", "Waiting for ACP startup was interrupted");
        }
    }

    // The failed spawn never enters `processes`, so nothing else would reap it:
    // dump the tail, then kill the whole tree so the agent can't outlive the failure.
    private void cleanupFailedSpawn(AcpProcessLauncher.StartedAcpProcess started, Path stderrDumpPath) {
        if (started != null) {
            AcpStderrLogWriter.write(stderrDumpPath, started.connection().takeStderrTail());
        }
        processLauncher.stop(started);
    }

    void configureProcessEnvironment(ProcessBuilder builder, UUID runId, String codingAgent, Path workspaceRoot) {
        processLauncher.configureProcessEnvironment(builder, runId, codingAgent, workspaceRoot);
    }

    @Override
    public synchronized boolean hasCapacity(UUID runId) {
        AcpRunProcess existing = processes.get(runId);
        if (existing != null && existing.process().isAlive()) {
            return true;
        }
        if (existing != null) {
            if (processLauncher.hasManagedGroup(existing.process())) {
                if (removeAndDestroy(runId, AcpProcessStatus.STOPPED, "previous ACP leader exited") != null) {
                    publishSlotFreed();
                }
            } else {
                processes.remove(runId);
            }
        }
        Consumer consumer = runState.find(runId)
                .map(run -> run.launchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
                        ? Consumer.BENCHMARK : Consumer.RUN).orElse(Consumer.RUN);
        return !(consumer == Consumer.BENCHMARK && benchmarkJudgePending && !reservations.containsKey(runId))
                && hasCapacity(runId, consumer);
    }

    @Override
    public synchronized void setBenchmarkJudgePending(boolean pending) {
        benchmarkJudgePending = pending;
    }

    @Override
    public synchronized boolean reserveRunSlot(UUID runId) {
        if (runProcessOwners.containsKey(runId)) {
            return false;
        }
        var run = runState.find(runId).orElse(null);
        if (run == null || run.status() != RunStatus.QUEUED) {
            return false;
        }
        Consumer consumer = run.launchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
                ? Consumer.BENCHMARK : Consumer.RUN;
        try {
            if (hasTrackedSlot(runId)) {
                reservations.put(runId, consumer);
            } else {
                reserveSlot(runId, consumer);
            }
            runProcessOwners.put(runId, RunProcessOwner.CONTINUATION);
            return true;
        } catch (AcpProcessLimitReachedException ex) {
            return false;
        }
    }

    @Override
    public void releaseRunSlot(UUID runId) {
        boolean released;
        synchronized (this) {
            if (!runProcessOwners.remove(runId, RunProcessOwner.CONTINUATION)) return;
            released = !startingRuns.contains(runId) && !unconfirmedStops.containsKey(runId)
                    && reservations.remove(runId) != null;
        }
        if (released) publishSlotFreed();
    }

    @Override
    public synchronized boolean tryAcquireGateAskProcess(UUID runId) {
        return runProcessOwners.putIfAbsent(runId, RunProcessOwner.GATE_ASK) == null;
    }

    @Override
    public synchronized void releaseGateAskProcess(UUID runId) {
        runProcessOwners.remove(runId, RunProcessOwner.GATE_ASK);
    }

    @Override
    public synchronized boolean reserveBenchmarkSlot(UUID owner) {
        if (pendingJudgeReleases.contains(owner)) return false;
        if (judgeOwners.contains(owner)) return true;
        if (!hasCapacity(owner, Consumer.BENCHMARK)) return false;
        reserveSlot(owner, Consumer.BENCHMARK, true);
        judgeOwners.add(owner);
        return true;
    }

    @Override
    public void releaseBenchmarkSlot(UUID owner) {
        if (releaseBenchmarkSlotLocked(owner, false)) {
            publishSlotFreed();
        }
    }

    private synchronized boolean releaseBenchmarkSlotLocked(UUID owner, boolean retry) {
        if (!judgeOwners.contains(owner) || (retry && !pendingJudgeReleases.contains(owner))) {
            return false;
        }
        // Confirm exact launch tickets even if no Process was returned. A managed
        // retry holds the recovery permit while confirming and clearing registration.
        if (retry && processLauncher.hasUnconfirmedProcesses(owner)
                && !processLauncher.confirmCleanupProcesses(owner)) {
            return false;
        }
        try {
            awaitRunStartup(owner);
            removeAndDestroy(owner, AcpProcessStatus.STOPPED, "Final Judge worker finished");
            if (hasUnconfirmedProcesses(owner)) {
                throw new RunWorkerUnavailableException("Final Judge ACP process exit is not confirmed");
            }
            judgeOwners.remove(owner);
            reservations.remove(owner);
            pendingJudgeReleases.remove(owner);
            return true;
        } catch (RuntimeException failure) {
            pendingJudgeReleases.add(owner);
            throw failure;
        }
    }

    void retryPendingBenchmarkReleases() {
        List<UUID> pending;
        synchronized (this) {
            pending = List.copyOf(pendingJudgeReleases);
        }
        for (UUID owner : pending) {
            try {
                boolean released;
                try (var cleanup = processLauncher.tryBeginCleanupWithProcessRecovery(owner)) {
                    if (processLauncher.managedWorker() != null && cleanup == null) {
                        continue;
                    }
                    released = releaseBenchmarkSlotLocked(owner, true);
                }
                if (released) {
                    publishSlotFreed();
                }
            } catch (RuntimeException failure) {
                log.debug("Final Judge ACP cleanup still pending for case {}", owner, failure);
            }
        }
    }

    @Override
    public void ensureProcess(AcpRunLaunch run, String codingAgent) {
        ensureRunProcess(run, codingAgent);
    }

    @Override
    public void stop(UUID runId, String reason) {
        AcpRunProcess process = removeAndDestroy(runId, AcpProcessStatus.STOPPED, reason);
        if (process != null) {
            publishSlotFreed();
        }
    }

    @Override
    public synchronized void suspendIdle(UUID runId) {
        AcpRunProcess existing = processes.get(runId);
        if (existing == null || existing.status() != AcpProcessStatus.IDLE || runProcessOwners.containsKey(runId)
                || !isGateWaitProcess(existing)) {
            return;
        }
        AcpRunProcess process = removeAndDestroy(runId, AcpProcessStatus.SUSPENDED, "idle timeout");
        if (process != null) {
            publishSlotFreed();
        }
    }

    void sweepProcess(AcpRunProcess process, Instant cutoff) {
        if (sweepProcessLocked(process, cutoff)) {
            publishSlotFreed();
        }
    }

    private synchronized boolean sweepProcessLocked(AcpRunProcess process, Instant cutoff) {
        UUID runId = process.runId();
        if (shuttingDown || processes.get(runId) != process || startingRuns.contains(runId)
                || runProcessOwners.containsKey(runId)) {
            return false;
        }

        var worker = processLauncher.managedWorker();
        OwnedRun owned = worker == null ? null : ownedProcessState.snapshot(worker, runId).orElse(null);
        RunStatus runStatus = owned != null ? owned.status()
                : runState.find(runId).map(WorkerRunProcessState.RunState::status).orElse(null);
        if (runStatus == null) {
            return false; // Synthetic owners such as a Final Judge have no Run row.
        }
        if (worker != null && owned == null) {
            return removeAndDestroy(runId, AcpProcessStatus.STOPPED, "worker no longer owns run", () -> false) != null;
        }
        if (runStatus.isTerminal()) {
            return removeSweptProcess(runId, owned, AcpProcessStatus.STOPPED, "run reached terminal status") != null;
        }
        if (!RunStatus.gateWaitStatuses().contains(runStatus)) {
            return false;
        }
        if (!process.process().isAlive()) {
            removeSweptProcess(runId, owned, AcpProcessStatus.SUSPENDED, "agent process died while run waits in gate");
            return false;
        }
        return process.status() == AcpProcessStatus.IDLE && process.lastSeenAt().isBefore(cutoff)
                && removeSweptProcess(runId, owned, AcpProcessStatus.SUSPENDED, "idle timeout") != null;
    }

    private AcpRunProcess removeSweptProcess(UUID runId, OwnedRun owned, AcpProcessStatus status, String reason) {
        if (owned == null) {
            return removeAndDestroy(runId, status, reason);
        }
        // Use the fence captured before stopping. A newer Run state may belong to a different owner or attempt.
        return removeAndDestroy(runId, status, reason, () -> ownedProcessState.clear(owned, status, Instant.now()));
    }

    private AcpRunProcess removeAndDestroy(UUID runId, AcpProcessStatus status, String reason) {
        return removeAndDestroy(runId, status, reason, () -> {
            persistStopped(runId, status);
            return true;
        });
    }

    private synchronized AcpRunProcess removeAndDestroy(UUID runId, AcpProcessStatus status, String reason,
            BooleanSupplier recordStop) {
        awaitRunStartup(runId);
        AcpRunProcess process = processes.get(runId);
        if (unconfirmedStops.containsKey(runId)
                && (process == null || !processLauncher.hasManagedGroup(process.process()))) {
            throw unconfirmedStops.get(runId);
        }
        if (process != null) {
            try {
                destroy(process);
            } catch (RuntimeException ex) {
                unconfirmedStops.put(runId, ex);
                throw ex;
            }
            unconfirmedStops.remove(runId);
            if (recordStop.getAsBoolean()) {
                markProcessMarkerStopped(process, status, reason);
            }
        }
        processes.remove(runId);
        if (runProcessOwners.get(runId) != RunProcessOwner.CONTINUATION) reservations.remove(runId);
        benchmarkProcesses.remove(runId);
        // ACP may restart a judge process during a retry. Its worker still owns the slot.
        if (judgeOwners.contains(runId)) reservations.put(runId, Consumer.BENCHMARK);
        return process;
    }

    public synchronized void cancelTurn(UUID runId, String sessionId) {
        AcpRunProcess process = processes.get(runId);
        if (process == null || unconfirmedStops.containsKey(runId) || !process.process().isAlive()
                || TextUtil.trimToNull(sessionId) == null) {
            return;
        }
        try {
            process.connection().cancel(sessionId);
        } finally {
            // A transport failure requires a fresh connection for the next turn.
            if (process.connection().hasFailed()) {
                stop(runId, "ACP connection failed during Gate Ask");
            }
        }
    }

    @Override
    public CleanupResult cleanupOrphan(UUID runId, Long pid, Instant startedAt, String command,
                                        AcpProcessStatus resultStatus) {
        if (processLauncher.managedWorker() != null) {
            // The owned runtime establishes exit through tickets and the worker's previous-writer fence.
            return CleanupResult.SKIPPED;
        }
        if (pid == null) {
            persistStopped(runId, resultStatus);
            return CleanupResult.CLEANED;
        }
        java.util.Optional<ProcessHandle> handle;
        try {
            handle = ProcessHandle.of(pid);
        } catch (IllegalArgumentException | SecurityException ex) {
            log.warn(
                    "acp_orphan_process_cleanup_skipped run_id={} pid={} reason=process_handle_unavailable",
                    runId,
                    pid,
                    ex
            );
            return CleanupResult.SKIPPED;
        }
        if (handle.isPresent() && !matchesRecordedProcess(handle.get(), startedAt, command)) {
            log.warn(
                    "acp_orphan_process_cleanup_skipped run_id={} pid={} reason=process_identity_mismatch",
                    runId,
                    pid
            );
            return CleanupResult.SKIPPED;
        }
        handle.ifPresent(this::terminateProcessTree);
        persistStopped(runId, resultStatus);
        return CleanupResult.CLEANED;
    }

    public synchronized AcpRuntimeStatusSnapshot snapshot() {
        List<AcpRuntimeStatusSnapshot.ProcessSnapshot> processSnapshots = processes.values().stream()
                .filter(process -> process.process().isAlive())
                .map(process -> new AcpRuntimeStatusSnapshot.ProcessSnapshot(
                        process.runId(),
                        process.codingAgent(),
                        process.command(),
                        process.status().name().toLowerCase()
                ))
                .toList();
        Map<String, Integer> byAgent = new LinkedHashMap<>();
        for (AcpRuntimeStatusSnapshot.ProcessSnapshot process : processSnapshots) {
            byAgent.merge(process.codingAgent(), 1, Integer::sum);
        }
        var limits = limits();
        int occupied = pooledLiveCount();
        int assistantSlots = assistantLiveCount();
        int benchmarkSlots = benchmarkLiveCount();
        int modelProbeSlots = count(Consumer.MODEL_PROBE);
        // The process list can include benchmark processes and exclude slots that are still reserved.
        int runSlots = occupied - assistantSlots - benchmarkSlots;
        return new AcpRuntimeStatusSnapshot(
                limits.total(),
                processSnapshots.size(),
                assistantSlots,
                benchmarkSlots,
                byAgent,
                processSnapshots,
                null,
                new AcpRuntimeStatusSnapshot.Pool(occupied, runSlots, assistantSlots, limits.assistant(),
                        benchmarkSlots, limits.benchmark(), modelProbeSlots)
        );
    }

    synchronized List<AcpRunProcess> liveProcesses() {
        return processes.values().stream()
                .filter(process -> process.process().isAlive())
                .toList();
    }

    // Full tracked set (liveProcesses() + entries whose OS process already died):
    // the sweeper needs it to reach dead entries of gate-wait runs, which the
    // alive-filtered view hides (wf_68069663 #3).
    synchronized List<AcpRunProcess> trackedProcesses() {
        return List.copyOf(processes.values());
    }

    synchronized boolean beginPreparedPrompt(AcpRunProcess process) {
        UUID runId = process.runId();
        if (processes.get(runId) != process || !process.process().isAlive()
                || unconfirmedStops.containsKey(runId) || process.connection().hasFailed()) {
            return false;
        }
        markStatus(runId, AcpProcessStatus.ACTIVE);
        return true;
    }

    synchronized void finishPreparedPrompt(AcpRunProcess process) {
        if (processes.get(process.runId()) == process) {
            markStatus(process.runId(), AcpProcessStatus.IDLE);
        }
    }

    void stopPreparedProcess(AcpRunProcess expected, String reason) {
        boolean slotFreed;
        synchronized (this) {
            if (processes.get(expected.runId()) != expected) {
                return;
            }
            slotFreed = removeAndDestroy(expected.runId(), AcpProcessStatus.STOPPED, reason) != null
                    && !judgeOwners.contains(expected.runId());
        }
        if (slotFreed) {
            publishSlotFreed();
        }
    }

    synchronized void markStatus(UUID runId, AcpProcessStatus status) {
        AcpRunProcess process = processes.get(runId);
        if (process == null || !process.process().isAlive() || unconfirmedStops.containsKey(runId)) {
            return;
        }
        process.mark(status, Instant.now());
        persistProcessState(runId, process, status, process.process().pid());
    }

    public synchronized int liveCount() {
        return (int) processes.values().stream()
                .filter(p -> holdsProcessSlot(p) && !judgeOwners.contains(p.runId())).count()
                + (int) reservations.keySet().stream()
                        .filter(id -> !judgeOwners.contains(id) && !hasTrackedSlot(id)).count()
                + judgeOwners.size();
    }

    public synchronized int benchmarkLiveCount() {
        return count(Consumer.BENCHMARK);
    }

    public synchronized int assistantLiveCount() {
        return count(Consumer.ASSISTANT);
    }

    public synchronized UUID acquireTransientSlot() {
        int probes = count(Consumer.MODEL_PROBE);
        if (shuttingDown || probes >= MODEL_PROBE_LIMIT) {
            throw new AcpProcessLimitReachedException("ACP model probe capacity reached",
                    Map.of("process_kind", Consumer.MODEL_PROBE.name(), "max_live_processes", MODEL_PROBE_LIMIT,
                            "live_processes", probes));
        }
        UUID owner = UUID.randomUUID();
        reservations.put(owner, Consumer.MODEL_PROBE);
        return owner;
    }

    public void releaseTransientSlot(UUID owner) {
        releaseSlot(owner);
    }

    public synchronized void acquireAssistantSlot(UUID owner) {
        reserveSlot(owner, Consumer.ASSISTANT);
    }

    public void releaseAssistantSlot(UUID owner) {
        releaseSlot(owner);
    }

    private void releaseSlot(UUID owner) {
        boolean released;
        synchronized (this) { released = reservations.remove(owner) != null; }
        if (released) publishSlotFreed();
    }

    private int count(Consumer consumer) {
        int reserved = (int) reservations.entrySet().stream()
                .filter(entry -> entry.getValue() == consumer && !judgeOwners.contains(entry.getKey())
                        && !hasTrackedSlot(entry.getKey())).count();
        if (consumer == Consumer.BENCHMARK) {
            reserved += judgeOwners.size() + (int) processes.values().stream()
                    .filter(p -> benchmarkProcesses.contains(p.runId()) && !judgeOwners.contains(p.runId())
                            && holdsProcessSlot(p)).count();
        }
        return reserved;
    }

    private boolean hasTrackedSlot(UUID runId) {
        AcpRunProcess process = processes.get(runId);
        return process != null && holdsProcessSlot(process);
    }

    private boolean holdsProcessSlot(AcpRunProcess process) {
        return process.process().isAlive() || unconfirmedStops.containsKey(process.runId())
                || processLauncher.hasManagedGroup(process.process());
    }

    private ru.hgd.sdlc.application.settings.AcpCapacityLimits limits() {
        return settings.getAcpCapacityLimits();
    }

    private boolean available(Consumer consumer, ru.hgd.sdlc.application.settings.AcpCapacityLimits limits) {
        return pooledLiveCount() < limits.total()
                && (consumer != Consumer.BENCHMARK || count(consumer) < limits.benchmark())
                && (consumer != Consumer.ASSISTANT || count(consumer) < limits.assistant());
    }

    private int pooledLiveCount() {
        return liveCount() - count(Consumer.MODEL_PROBE);
    }

    private boolean hasCapacity(UUID owner, Consumer consumer) {
        if (reservations.containsKey(owner)) return true;
        var limits = limits();
        if (available(consumer, limits)) return true;
        boolean benchmarkFull = consumer == Consumer.BENCHMARK && count(consumer) >= limits.benchmark();
        // A disabled consumer must not evict somebody else's idle process.
        if ((consumer == Consumer.BENCHMARK && limits.benchmark() == 0)
                || (consumer == Consumer.ASSISTANT && count(consumer) >= limits.assistant())) return false;
        processes.values().stream()
                .filter(p -> p.process().isAlive() && p.status() == AcpProcessStatus.IDLE)
                .filter(p -> !runProcessOwners.containsKey(p.runId()))
                .filter(p -> !benchmarkFull || benchmarkProcesses.contains(p.runId()))
                .filter(this::isGateWaitProcess)
                .min(Comparator.comparing(AcpRunProcess::lastSeenAt))
                .ifPresent(p -> {
                    removeAndDestroy(p.runId(), AcpProcessStatus.SUSPENDED, "capacity needed");
                    publishSlotFreed();
                });
        return available(consumer, limits);
    }

    private void reserveSlot(UUID owner, Consumer consumer) {
        reserveSlot(owner, consumer, false);
    }

    private void reserveSlot(UUID owner, Consumer consumer, boolean judge) {
        if (reservations.containsKey(owner)) {
            if (reservations.get(owner) != consumer) throw new IllegalStateException("ACP reservation owner changed");
            return;
        }
        if ((consumer == Consumer.BENCHMARK && benchmarkJudgePending && !judge) || !hasCapacity(owner, consumer)) {
            throw new AcpProcessLimitReachedException("ACP process capacity reached",
                    Map.of("process_kind", consumer.name(), "max_live_processes", limits().total(),
                            "live_processes", pooledLiveCount()));
        }
        reservations.put(owner, consumer);
    }

    /**
     * Terminate a process and its whole descendant tree (SIGTERM then
     * SIGKILL after processTerminationWait). Exposed so the
     * assistant session store reuses the run-path's process-tree kill
     * (fixes 0d8af47b/b20fbe76): a bare {@code process.destroy()} only
     * signals the direct {@code bash} child, which does not forward
     * SIGTERM to the spawned agent, leaving orphan agent processes.
     */
    public void destroyProcessTree(Process process) {
        processLauncher.stopProcessTree(process);
    }

    private boolean isGateWaitProcess(AcpRunProcess process) {
        return runState.find(process.runId())
                .map(run -> RunStatus.gateWaitStatuses().contains(run.status()))
                .orElse(false);
    }

    private void publishSlotFreed() {
        if (shuttingDown) {
            return;
        }
        eventPublisher.publishEvent(new AcpSlotFreedEvent());
    }

    // The acp_process_* columns are telemetry: a lost race on @Version (the run row is a hot
    // spot during a turn) must never surface — markStatus fires from the turn's finally path,
    // and an exception here would replace the result of a minutes-long agent run.
    private void persistProcessState(UUID runId, AcpRunProcess process, AcpProcessStatus status, Long pid) {
        try {
            var owner = processLauncher.managedWorker();
            if (owner != null && ownedProcessState != null) {
                ownedProcessState.snapshot(owner, runId).ifPresent(expected ->
                        ownedProcessState.record(expected,
                                new ProcessState(status, pid, process.startedAt(), process.lastSeenAt(), process.command())));
                return;
            }
            runState.recordUnmanaged(runId, status, pid, process.startedAt(), process.lastSeenAt(), process.command());
        } catch (OptimisticLockingFailureException ex) {
            log.warn("acp_process_state_update_skipped runId={} status={} reason=optimistic_lock", runId, status);
        }
    }

    private void persistStopped(UUID runId, AcpProcessStatus status) {
        try {
            var owner = processLauncher.managedWorker();
            if (owner != null && ownedProcessState != null) {
                ownedProcessState.snapshot(owner, runId).ifPresent(expected ->
                        ownedProcessState.clear(expected, status, Instant.now()));
                return;
            }
            runState.clearUnmanaged(runId, status, Instant.now());
        } catch (OptimisticLockingFailureException ex) {
            log.warn("acp_process_state_update_skipped runId={} status={} reason=optimistic_lock", runId, status);
        }
    }

    private boolean matchesRecordedProcess(ProcessHandle handle, Instant recordedStartedAt, String recordedCommand) {
        ProcessHandle.Info info = handle.info();
        java.util.Optional<Instant> actualStartedAt = info.startInstant();
        if (recordedStartedAt == null || actualStartedAt.isEmpty()) {
            return false;
        }
        Duration startDelta = Duration.between(recordedStartedAt, actualStartedAt.get()).abs();
        if (startDelta.compareTo(PROCESS_IDENTITY_START_TOLERANCE) > 0) {
            return false;
        }
        String expectedCommand = TextUtil.trimToNull(recordedCommand);
        if (expectedCommand == null) {
            return false;
        }
        String actualCommandLine = info.commandLine().map(String::trim).orElse("");
        String actualCommand = info.command().map(String::trim).orElse("");
        return actualCommandLine.equals(expectedCommand)
                || actualCommandLine.contains(expectedCommand)
                || actualCommand.equals(expectedCommand);
    }

    private void writeProcessMarker(AcpRunProcess process) throws IOException {
        Path marker = process.workspaceRoot().resolve(".hgsdlc").resolve("acp").resolve("process.json");
        Files.createDirectories(marker.getParent());
        ObjectNode node = objectMapper.createObjectNode();
        node.put("run_id", process.runId().toString());
        if (processLauncher.hasManagedGroup(process.process())) {
            node.put("diagnostic_pid", process.process().pid());
        } else {
            node.put("pid", process.process().pid());
            node.put("command", process.command());
        }
        node.put("started_at", process.startedAt() == null ? null : process.startedAt().toString());
        node.put("backend_pid", ProcessHandle.current().pid());
        Files.writeString(marker, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node));
    }

    private void markProcessMarkerStopped(AcpRunProcess process, AcpProcessStatus status, String reason) {
        Path marker = process.workspaceRoot().resolve(".hgsdlc").resolve("acp").resolve("process.json");
        try {
            ObjectNode node = Files.exists(marker)
                    ? (ObjectNode) objectMapper.readTree(marker.toFile())
                    : objectMapper.createObjectNode();
            node.put("status", status.name().toLowerCase());
            node.put("stopped_at", Instant.now().toString());
            node.put("stop_reason", reason);
            Files.writeString(marker, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node));
        } catch (IOException | ClassCastException ignored) {
        }
    }

    private void destroy(AcpRunProcess process) {
        processLauncher.stop(new AcpProcessLauncher.StartedAcpProcess(
                process.command(),
                process.process(),
                process.connection(),
                process.startedAt()
        ));
    }

    private void terminateProcessTree(ProcessHandle handle) {
        terminateCapturedProcessTree(captureProcessTree(handle));
    }

    private List<ProcessHandle> captureProcessTree(ProcessHandle handle) {
        List<ProcessHandle> processTree = new ArrayList<>(handle.descendants()
                .sorted(Comparator.comparing(ProcessHandle::pid).reversed())
                .toList());
        processTree.add(handle);
        return processTree;
    }

    private void terminateCapturedProcessTree(List<ProcessHandle> processTree) {
        for (ProcessHandle handle : processTree) {
            if (handle.isAlive()) {
                handle.destroy();
            }
        }
        if (waitForExit(processTree, processTerminationWait)) {
            return;
        }
        for (ProcessHandle handle : processTree) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
    }

    private boolean waitForExit(List<ProcessHandle> processTree, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (processTree.stream().anyMatch(ProcessHandle::isAlive)) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    @PreDestroy
    void shutdown() {
        java.util.Set<UUID> runIds;
        synchronized (this) {
            shuttingDown = true;
            runIds = new java.util.HashSet<>(processes.keySet());
            runIds.addAll(startingRuns);
        }
        for (UUID runId : runIds) {
            try {
                stop(runId, "backend shutdown");
            } catch (RuntimeException ex) {
                log.error("ACP process cleanup unconfirmed at shutdown: run_id={}", runId, ex);
            }
        }
    }
}
