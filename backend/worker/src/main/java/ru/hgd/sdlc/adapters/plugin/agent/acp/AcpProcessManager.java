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
import ru.hgd.sdlc.application.execution.event.AcpSlotFreedEvent;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState;
import ru.hgd.sdlc.application.execution.service.OwnedAcpProcessState.ProcessState;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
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
    private final ExecutionRunRepository runRepository;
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
    private enum RunProcessOwner { CONTINUATION, GATE_ASK }
    private final Map<UUID, RunProcessOwner> runProcessOwners = new java.util.HashMap<>();
    private OwnedAcpProcessState ownedProcessState;
    private boolean benchmarkJudgePending;
    private volatile boolean shuttingDown;

    @Autowired
    public AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AcpProcessLauncher processLauncher,
            @org.springframework.beans.factory.annotation.Value("${hgsdlc.acp.termination-grace:2s}")
            Duration processTerminationWait
    ) {
        this.processTerminationWait = processTerminationWait;
        this.settings = settings;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runRepository = runRepository;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.processLauncher = processLauncher;
    }

    AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher
    ) {
        this(
                settings,
                runWorkspacePaths,
                runRepository,
                objectMapper,
                eventPublisher,
                new AcpProcessLauncher(settings, objectMapper),
                Duration.ofSeconds(2)
        );
    }

    public AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AcpProcessLauncher processLauncher
    ) {
        this(settings, runWorkspacePaths, runRepository, objectMapper, eventPublisher,
                processLauncher, Duration.ofSeconds(2));
    }

    AcpProcessManager(
            AcpProcessSettings settings,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper
    ) {
        this(settings, runWorkspacePaths, runRepository, objectMapper, event -> {
        });
    }

    @Autowired
    void setOwnedProcessState(OwnedAcpProcessState ownedProcessState) {
        this.ownedProcessState = ownedProcessState;
    }

    public AcpRunProcess ensureRunProcess(RunEntity run, String codingAgent) {
        return ensureRunProcess(run, codingAgent, List.of(), Map.of(), "", null);
    }

    // stderrDumpPath: when a fresh spawn fails, the process's stderr tail is written
    // there before rethrowing — the connection dies with the failure, so the caller
    // can no longer reach the buffer.
    public AcpRunProcess ensureRunProcess(
            RunEntity run,
            String codingAgent,
            List<String> additionalCliArgs,
            Map<String, String> environment,
            String mcpConfigFingerprint,
            Path stderrDumpPath
    ) {
        UUID runId = run.getId();
        requireRunAdmission(runId);
        String fingerprint = TextUtil.trimToNull(mcpConfigFingerprint) == null ? "" : mcpConfigFingerprint;
        Consumer consumer = run.getLaunchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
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

    private synchronized boolean isJudgeOwner(UUID runId) {
        return judgeOwners.contains(runId);
    }

    private void requireRunAdmission(UUID runId) {
        RunEntity run = runRepository.findById(runId).orElse(null);
        // A pending Gate request can outlive both the Run row and its workspace cleanup job.
        boolean deleted = run == null && processLauncher.managedWorker() != null && !isJudgeOwner(runId);
        if (deleted || (run != null && run.getClearedAt() != null)) {
            throw new AcpRuntimeException("ACP_SESSION_MISSING", "Run workspace was cleared");
        }
        if (run != null && run.getStatus() != null && run.getStatus().isStoppingOrCancelled()) {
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

    private AcpRunProcess startReservedRunProcess(RunEntity run, String codingAgent, List<String> additionalCliArgs,
            Map<String, String> environment, String fingerprint, Path stderrDumpPath, Consumer consumer) {
        UUID runId = run.getId();
        AcpProcessLauncher.StartedAcpProcess started = null;
        AcpRunProcess candidate = null;
        Path workspaceRoot = null;
        try {
            workspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run).toAbsolutePath().normalize();
            boolean openCodeJudge = "opencode".equals(TextUtil.normalize(codingAgent)) && isJudgeOwner(runId);
            started = openCodeJudge
                    ? processLauncher.startTransient(codingAgent, workspaceRoot, runId, additionalCliArgs, environment,
                            stderrDumpPath, AcpProcessLauncher.DEFAULT_HANDSHAKE_TIMEOUT)
                    : processLauncher.startRun(codingAgent, workspaceRoot, runId, additionalCliArgs, environment, stderrDumpPath);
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

    void configureProcessEnvironment(ProcessBuilder builder, RunEntity run, String codingAgent, Path workspaceRoot) {
        processLauncher.configureProcessEnvironment(builder, run.getId(), codingAgent, workspaceRoot);
    }

    @Override
    public synchronized boolean hasCapacity(UUID runId) {
        AcpRunProcess existing = processes.get(runId);
        if (existing != null && existing.process().isAlive()) {
            return true;
        }
        if (existing != null) {
            processes.remove(runId);
        }
        Consumer consumer = runRepository.findById(runId)
                .map(run -> run.getLaunchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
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
        RunEntity run = runRepository.findById(runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.QUEUED) {
            return false;
        }
        Consumer consumer = run.getLaunchSource() == ru.hgd.sdlc.domain.execution.RunLaunchSource.BENCHMARK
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
        if (judgeOwners.contains(owner)) return true;
        if (!hasCapacity(owner, Consumer.BENCHMARK)) return false;
        reserveSlot(owner, Consumer.BENCHMARK, true);
        judgeOwners.add(owner);
        return true;
    }

    @Override
    public void releaseBenchmarkSlot(UUID owner) {
        synchronized (this) {
            awaitRunStartup(owner);
            judgeOwners.remove(owner);
            removeAndDestroy(owner, AcpProcessStatus.STOPPED, "Final Judge worker finished");
        }
        publishSlotFreed();
    }

    @Override
    public void ensureProcess(RunEntity run, String codingAgent) {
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
                : runRepository.findById(runId).map(RunEntity::getStatus).orElse(null);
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
        AcpRunProcess stopped;
        synchronized (this) {
            if (processes.get(expected.runId()) != expected) {
                return;
            }
            stopped = removeAndDestroy(expected.runId(), AcpProcessStatus.STOPPED, reason);
        }
        if (stopped != null) {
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
        return runRepository.findById(process.runId())
                .map(run -> RunStatus.gateWaitStatuses().contains(run.getStatus()))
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
            runRepository.findById(runId).ifPresent(run -> {
                run.setAcpProcessStatus(status);
                run.setAcpProcessStartedAt(process.startedAt());
                run.setAcpProcessLastSeenAt(process.lastSeenAt());
                run.setAcpProcessCommand(process.command());
                run.setAcpProcessPid(pid);
                runRepository.save(run);
            });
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
            runRepository.findById(runId).ifPresent(run -> {
                run.setAcpProcessStatus(status);
                run.setAcpProcessLastSeenAt(Instant.now());
                run.setAcpProcessPid(null);
                runRepository.save(run);
            });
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
