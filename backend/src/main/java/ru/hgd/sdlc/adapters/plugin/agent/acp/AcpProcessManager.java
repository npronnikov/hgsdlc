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
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.AcpRuntimeStatusSnapshot;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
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
import java.util.concurrent.atomic.AtomicInteger;

@Component
public class AcpProcessManager implements AcpProcessLifecyclePort {
    private static final Logger log = LoggerFactory.getLogger(AcpProcessManager.class);
    /** Грейс TERM→SIGKILL: в проде 2s, в тестах короче (свойство hgsdlc.acp.termination-grace). */
    private final Duration processTerminationWait;
    private static final Duration PROCESS_IDENTITY_START_TOLERANCE = Duration.ofSeconds(5);

    private final SettingsService settingsService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ExecutionRunRepository runRepository;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final AcpProcessLauncher processLauncher;
    private final ConcurrentHashMap<UUID, AcpRunProcess> processes = new ConcurrentHashMap<>();
    private final AtomicInteger assistantLiveProcessCount = new AtomicInteger();
    private final AtomicInteger transientLiveProcessCount = new AtomicInteger();
    private volatile boolean shuttingDown;

    @Autowired
    public AcpProcessManager(
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AcpProcessLauncher processLauncher,
            @org.springframework.beans.factory.annotation.Value("${hgsdlc.acp.termination-grace:2s}")
            Duration processTerminationWait
    ) {
        this.processTerminationWait = processTerminationWait;
        this.settingsService = settingsService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runRepository = runRepository;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.processLauncher = processLauncher;
    }

    AcpProcessManager(
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher
    ) {
        this(
                settingsService,
                runWorkspacePaths,
                runRepository,
                objectMapper,
                eventPublisher,
                new AcpProcessLauncher(settingsService, objectMapper),
                Duration.ofSeconds(2)
        );
    }

    public AcpProcessManager(
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            AcpProcessLauncher processLauncher
    ) {
        this(settingsService, runWorkspacePaths, runRepository, objectMapper, eventPublisher,
                processLauncher, Duration.ofSeconds(2));
    }

    AcpProcessManager(
            SettingsService settingsService,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionRunRepository runRepository,
            ObjectMapper objectMapper
    ) {
        this(settingsService, runWorkspacePaths, runRepository, objectMapper, event -> {
        });
    }

    public synchronized AcpRunProcess ensureRunProcess(RunEntity run, String codingAgent) {
        return ensureRunProcess(run, codingAgent, List.of(), Map.of(), "", null);
    }

    // stderrDumpPath: when a fresh spawn fails, the process's stderr tail is written
    // there before rethrowing — the connection dies with the failure, so the caller
    // can no longer reach the buffer.
    public synchronized AcpRunProcess ensureRunProcess(
            RunEntity run,
            String codingAgent,
            List<String> additionalCliArgs,
            Map<String, String> environment,
            String mcpConfigFingerprint,
            Path stderrDumpPath
    ) {
        // This check shares the process monitor with stop(), including when
        // a worker retries an ACP call after cancellation closed the connection.
        if (runRepository.findById(run.getId()).map(RunEntity::getStatus).orElse(null) == RunStatus.CANCELLED) {
            throw new AcpRuntimeException("RUN_CANCELLED", "Run cancelled by user");
        }
        String normalizedFingerprint = TextUtil.trimToNull(mcpConfigFingerprint) == null ? "" : mcpConfigFingerprint;
        AcpRunProcess existing = processes.get(run.getId());
        if (existing != null && existing.process().isAlive()) {
            if (!existing.mcpConfigFingerprint().equals(normalizedFingerprint)) {
                processes.remove(run.getId());
                destroy(existing);
                persistStopped(run.getId(), AcpProcessStatus.STOPPED);
                markProcessMarkerStopped(existing, AcpProcessStatus.STOPPED, "MCP configuration changed");
            } else {
                existing.mark(AcpProcessStatus.IDLE, Instant.now());
                persistProcessState(run.getId(), existing, AcpProcessStatus.IDLE, existing.process().pid());
                return existing;
            }
        }
        processes.remove(run.getId());
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        tryEvictLeastRecentlySeenIdleGateProcess(maxLive);
        int live = liveCount();
        if (live >= maxLive) {
            throw new AcpProcessLimitReachedException(
                    "ACP process limit reached",
                    Map.of(
                            "max_live_processes", maxLive,
                            "live_processes", live,
                            "run_id", run.getId().toString(),
                            "coding_agent", codingAgent
                    )
            );
        }

        Path workspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run).toAbsolutePath().normalize();
        AcpProcessLauncher.StartedAcpProcess started = null;
        try {
            started = processLauncher.start(
                    codingAgent,
                    workspaceRoot,
                    run.getId(),
                    additionalCliArgs,
                    environment,
                    stderrDumpPath
            );
            Instant now = Instant.now();
            AcpRunProcess runProcess = new AcpRunProcess(
                    run.getId(),
                    TextUtil.normalize(codingAgent),
                    started.command(),
                    started.process(),
                    started.connection(),
                    workspaceRoot,
                    now,
                    normalizedFingerprint,
                    new AcpRunProcess.State(AcpProcessStatus.IDLE, now)
            );
            processes.put(run.getId(), runProcess);
            writeProcessMarker(runProcess);
            persistProcessState(run.getId(), runProcess, AcpProcessStatus.IDLE, started.process().pid());
            return runProcess;
        } catch (IOException ex) {
            cleanupFailedSpawn(started, stderrDumpPath);
            throw new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to persist ACP process state: " + ex.getMessage());
        } catch (RuntimeException ex) {
            cleanupFailedSpawn(started, stderrDumpPath);
            throw ex instanceof AcpRuntimeException
                    ? ex
                    : new AcpRuntimeException("ACP_PROCESS_START_FAILED", "Failed to initialize ACP process: " + ex.getMessage());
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
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        if (liveCount() < maxLive) {
            return true;
        }
        tryEvictLeastRecentlySeenIdleGateProcess(maxLive);
        return liveCount() < maxLive;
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
    public void suspendIdle(UUID runId) {
        AcpRunProcess process = removeAndDestroy(runId, AcpProcessStatus.SUSPENDED, "idle timeout");
        if (process != null) {
            publishSlotFreed();
        }
    }

    // wf_68069663 #3: a tracked entry whose OS process already died while its run is
    // parked in a human gate is invisible to liveProcesses() and stop() only fires on
    // terminal run transitions — nothing else would ever remove it, so the sweeper
    // collects it here. Mirrors the idle-sweep removal (removeAndDestroy: destroy +
    // persist + marker) but publishes no AcpSlotFreedEvent: a dead process held no
    // live slot. The liveness guard runs under the same monitor as ensureRunProcess,
    // so the check-then-remove can never race a gate-resume respawn into destroying
    // a fresh live process.
    synchronized void collectDeadGateWaitProcess(UUID runId) {
        AcpRunProcess process = processes.get(runId);
        if (process == null || process.process().isAlive()) {
            return;
        }
        removeAndDestroy(runId, AcpProcessStatus.SUSPENDED, "agent process died while run waits in gate");
    }

    private synchronized AcpRunProcess removeAndDestroy(UUID runId, AcpProcessStatus status, String reason) {
        AcpRunProcess process = processes.remove(runId);
        if (process != null) {
            destroy(process);
            persistStopped(runId, status);
            markProcessMarkerStopped(process, status, reason);
        }
        return process;
    }

    public synchronized void cancelTurn(UUID runId, String sessionId) {
        AcpRunProcess process = processes.get(runId);
        if (process == null || !process.process().isAlive() || TextUtil.trimToNull(sessionId) == null) {
            return;
        }
        process.connection().cancel(sessionId);
    }

    @Override
    public CleanupResult cleanupOrphan(UUID runId, Long pid, Instant startedAt, String command,
                                        AcpProcessStatus resultStatus) {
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

    public AcpRuntimeStatusSnapshot snapshot() {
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
        // liveProcesses = run-path only; assistantLiveProcesses = in-UI assistant
        // agent processes (#1). Together they account for the full liveCount() the
        // shared acp_max_live_processes knob is measured against, so the operator
        // sees assistant usage that the capacity check already counts.
        return new AcpRuntimeStatusSnapshot(
                settingsService.getAcpMaxLiveProcesses(),
                processSnapshots.size(),
                assistantLiveProcessCount.get(),
                byAgent,
                processSnapshots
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

    synchronized void markStatus(UUID runId, AcpProcessStatus status) {
        AcpRunProcess process = processes.get(runId);
        if (process == null || !process.process().isAlive()) {
            return;
        }
        process.mark(status, Instant.now());
        persistProcessState(runId, process, status, process.process().pid());
    }

    public synchronized int liveCount() {
        return (int) processes.values().stream()
                .filter(process -> process.process().isAlive())
                .count() + assistantLiveProcessCount.get() + transientLiveProcessCount.get();
    }

    public synchronized void acquireTransientSlot() {
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        tryEvictLeastRecentlySeenIdleGateProcess(maxLive);
        int live = liveCount();
        if (live >= maxLive) {
            throw new AcpProcessLimitReachedException(
                    "ACP process limit reached",
                    Map.of(
                            "max_live_processes", maxLive,
                            "live_processes", live,
                            "process_kind", "model_probe"
                    )
            );
        }
        transientLiveProcessCount.incrementAndGet();
    }

    public synchronized void releaseTransientSlot() {
        if (transientLiveProcessCount.get() > 0) {
            transientLiveProcessCount.decrementAndGet();
            publishSlotFreed();
        }
    }

    /**
     * Live assistant (in-UI) agent processes. Counted toward {@link #liveCount()}
     * and the {@code acp_max_live_processes} knob so the run-path and the
     * assistant share one operator capacity control.
     */
    public int assistantLiveCount() {
        return assistantLiveProcessCount.get();
    }

    public void incrementAssistantLiveCount() {
        assistantLiveProcessCount.incrementAndGet();
    }

    public void decrementAssistantLiveCount() {
        assistantLiveProcessCount.updateAndGet(current -> Math.max(0, current - 1));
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

    private void tryEvictLeastRecentlySeenIdleGateProcess(int maxLive) {
        if (liveCount() < maxLive) {
            return;
        }
        processes.values().stream()
                .filter(process -> process.process().isAlive())
                .filter(process -> process.status() == AcpProcessStatus.IDLE)
                .sorted(Comparator.comparing(AcpRunProcess::lastSeenAt))
                .filter(this::isGateWaitProcess)
                .findFirst()
                .ifPresent(process -> suspendIdle(process.runId()));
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
        node.put("pid", process.process().pid());
        node.put("command", process.command());
        node.put("started_at", process.startedAt().toString());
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
                process.connection()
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
        shuttingDown = true;
        List<UUID> runIds = List.copyOf(processes.keySet());
        for (UUID runId : runIds) {
            stop(runId, "backend shutdown");
        }
    }
}
