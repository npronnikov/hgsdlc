package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunCleanupCandidate;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class RunWorkspaceCleanupService {
    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceCleanupService.class);
    private static final String RUN_SCOPE_DIR = ".hgsdlc";
    // FR-002: каталоги данных агента внутри корня рана (CodingAgents.runRootDataDirs:
    // .qwen/.claude/.gigacode/.opencode и .codex-home для codex) удаляются в cleanRunLocked
    // как прямые потомки рана — явно, а не как побочный эффект. .hgsdlc (RUN_SCOPE_DIR) не
    // затрагивается. Обход прямых потомков покрывает весь RUN_ROOT-набор без отдельного цикла.
    private static final long LOG_RETENTION_DAYS = 90;
    private static final long BYTES_PER_GB = 1024L * 1024L * 1024L;

    private final ExecutionRunRepository runRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final RunWorkspaceCleanupLogRepository cleanupLogRepository;
    private final SystemSettingStore settingStore;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final ClockPort clockPort;
    private final DiskSpacePort diskSpacePort;
    private final RunWorkflowLockService runWorkflowLockService;
    private final FailureSnapshotRepository failureSnapshots;
    private final RunRepositoryRepository runRepositories;
    private final FailureSnapshotTxService failureSnapshotTx;
    private final FailureSnapshotGitService failureSnapshotGit;
    private final JsonPayloads json;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private DebugContinuationTxService continuationTx;

    @org.springframework.beans.factory.annotation.Autowired
    void setDebugContinuationGuard(DebugContinuationTxService continuationTx) {
        this.continuationTx = continuationTx;
    }

    public RunWorkspaceCleanupService(
            ExecutionRunRepository runRepository,
            ExecutionAuditEventRepository auditEventRepository,
            RunWorkspaceCleanupLogRepository cleanupLogRepository,
            SystemSettingStore settingStore,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            ClockPort clockPort,
            DiskSpacePort diskSpacePort,
            RunWorkflowLockService runWorkflowLockService,
            FailureSnapshotRepository failureSnapshots,
            RunRepositoryRepository runRepositories,
            FailureSnapshotTxService failureSnapshotTx,
            FailureSnapshotGitService failureSnapshotGit,
            JsonPayloads json
    ) {
        this.runRepository = runRepository;
        this.auditEventRepository = auditEventRepository;
        this.cleanupLogRepository = cleanupLogRepository;
        this.settingStore = settingStore;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.clockPort = clockPort;
        this.diskSpacePort = diskSpacePort;
        this.runWorkflowLockService = runWorkflowLockService;
        this.failureSnapshots = failureSnapshots;
        this.runRepositories = runRepositories;
        this.failureSnapshotTx = failureSnapshotTx;
        this.failureSnapshotGit = failureSnapshotGit;
        this.json = json;
    }

    public CleanupWorkspaceResult cleanupWorkspaces(CleanupWorkspacesCommand command) {
        if (!running.compareAndSet(false, true)) {
            return new CleanupWorkspaceResult(0, 0, true);
        }
        try {
            String triggeredBy = command == null || command.triggeredBy() == null || command.triggeredBy().isBlank()
                    ? "system"
                    : command.triggeredBy();
            Instant now = clockPort.now();
            List<RunCleanupCandidate> runs = runRepository.findAllCleanupCandidates();
            Map<UUID, Instant> lastActivityByRunId = resolveLastActivityByRunId(runs);
            List<RunWorkspaceCleanupLogEntity> ageEntries = new ArrayList<>();
            cleanByAge(runs, lastActivityByRunId, triggeredBy, now, ageEntries);
            Set<UUID> ageCleanedRunIds = new HashSet<>();
            for (RunWorkspaceCleanupLogEntity entry : ageEntries) {
                ageCleanedRunIds.add(entry.getRunId());
            }
            List<RunWorkspaceCleanupLogEntity> lowSpaceEntries = new ArrayList<>();
            try {
                cleanForLowSpace(runs, lastActivityByRunId, ageCleanedRunIds, triggeredBy, now, lowSpaceEntries);
            } catch (RuntimeException ex) {
                log.warn("workspace_cleanup_low_space_failed", ex);
            }
            cleanupLogRepository.deleteByCleanedAtBefore(now.minus(LOG_RETENTION_DAYS, ChronoUnit.DAYS));
            long bytesFreed = 0;
            for (RunWorkspaceCleanupLogEntity entry : ageEntries) {
                bytesFreed += entry.getSizeBytes();
            }
            for (RunWorkspaceCleanupLogEntity entry : lowSpaceEntries) {
                bytesFreed += entry.getSizeBytes();
            }
            return new CleanupWorkspaceResult(ageEntries.size() + lowSpaceEntries.size(), bytesFreed);
        } finally {
            running.set(false);
        }
    }

    // дешёвая предпроверка: полный проход cleanupWorkspaces только при нехватке места
    public CleanupWorkspaceResult cleanupWorkspacesIfLowDisk(String triggeredBy) {
        long minFreeBytes = settingStore.getDiskMinFreeGb() * BYTES_PER_GB;
        if (minFreeBytes <= 0) {
            return new CleanupWorkspaceResult(0, 0, true);
        }
        Path workspaceRoot = Path.of(settingStore.getWorkspaceRoot()).toAbsolutePath().normalize();
        if (diskSpacePort.of(workspaceRoot).usableBytes() >= minFreeBytes) {
            return new CleanupWorkspaceResult(0, 0, true);
        }
        return cleanupWorkspaces(new CleanupWorkspacesCommand(triggeredBy));
    }

    private Map<UUID, Instant> resolveLastActivityByRunId(List<RunCleanupCandidate> runs) {
        Map<UUID, Instant> lastActivityByRunId = new HashMap<>();
        for (RunCleanupCandidate run : runs) {
            Instant lastActivity = run.createdAt();
            for (Instant candidate : new Instant[]{run.queuedAt(), run.startedAt(), run.finishedAt()}) {
                if (candidate != null && (lastActivity == null || candidate.isAfter(lastActivity))) {
                    lastActivity = candidate;
                }
            }
            if (lastActivity != null) {
                lastActivityByRunId.put(run.id(), lastActivity);
            }
        }
        for (ExecutionAuditEventRepository.RunLastActivity auditMax : auditEventRepository.findMaxEventTimeGroupedByRunId()) {
            lastActivityByRunId.merge(auditMax.runId(), auditMax.maxEventTime(), (current, audit) ->
                    audit.isAfter(current) ? audit : current);
        }
        return lastActivityByRunId;
    }

    private void cleanByAge(
            List<RunCleanupCandidate> runs,
            Map<UUID, Instant> lastActivityByRunId,
            String triggeredBy,
            Instant now,
            List<RunWorkspaceCleanupLogEntity> logEntries
    ) {
        int retentionDaysTerminal = settingStore.getWorkspaceRetentionDaysTerminal();
        int retentionDaysActive = settingStore.getWorkspaceRetentionDaysActive();
        for (RunCleanupCandidate run : runs) {
            if (run.benchmarkProtected()) continue;
            Instant lastActivity = lastActivityByRunId.get(run.id());
            if (lastActivity == null) {
                continue;
            }
            int retentionDays = run.status().isTerminal() ? retentionDaysTerminal : retentionDaysActive;
            if (lastActivity.plus(retentionDays, ChronoUnit.DAYS).isBefore(now)) {
                // снапшот мог устареть (QUEUED→RUNNING промоушен, апрув гейта): не удаляем только
                // промоушен в RUNNING; зависшие WAITING_GATE/RUNNING чистим по дизайну retention
                if (!run.status().isTerminal() && run.status() != RunStatus.RUNNING
                        && runRepository.findStatusById(run.id()).orElse(null) == RunStatus.RUNNING) {
                    log.info("workspace_cleanup_skip_running run_id={}", run.id());
                    continue;
                }
                cleanRun(run, WorkspaceCleanupReason.AGE, triggeredBy, now, logEntries);
            }
        }
    }

    private void cleanForLowSpace(
            List<RunCleanupCandidate> runs,
            Map<UUID, Instant> lastActivityByRunId,
            Set<UUID> ageCleanedRunIds,
            String triggeredBy,
            Instant now,
            List<RunWorkspaceCleanupLogEntity> logEntries
    ) {
        long minFreeBytes = settingStore.getDiskMinFreeGb() * BYTES_PER_GB;
        if (minFreeBytes <= 0) {
            return;
        }
        Path workspaceRoot = Path.of(settingStore.getWorkspaceRoot()).toAbsolutePath().normalize();
        if (diskSpacePort.of(workspaceRoot).usableBytes() >= minFreeBytes) {
            return;
        }
        List<RunCleanupCandidate> candidates = runs.stream()
                .filter(run -> !run.benchmarkProtected())
                .filter(run -> !ageCleanedRunIds.contains(run.id()))
                .filter(run -> run.status() != RunStatus.RUNNING)
                .filter(run -> lastActivityByRunId.get(run.id()) != null)
                // место меряем по текущему workspace_root — удаление файлов вне его тома порог не поднимет
                .filter(run -> runWorkspacePaths.resolveRunRoot(run.workspaceRoot(), run.id()).startsWith(workspaceRoot))
                .sorted(Comparator.comparing(run -> lastActivityByRunId.get(run.id())))
                .toList();
        for (RunCleanupCandidate run : candidates) {
            if (diskSpacePort.of(workspaceRoot).usableBytes() >= minFreeBytes) {
                break;
            }
            // статус перечитываем на момент удаления: снапшот мог устареть (QUEUED→RUNNING промоушен, апрув гейта)
            RunStatus currentStatus = runRepository.findStatusById(run.id()).orElse(null);
            if (currentStatus != null && resumableInWorkspace(currentStatus)) {
                log.info("workspace_cleanup_skip_resumable run_id={} status={}", run.id(), currentStatus);
                continue;
            }
            cleanRun(run, WorkspaceCleanupReason.LOW_SPACE, triggeredBy, now, logEntries);
        }
    }

    private static boolean resumableInWorkspace(RunStatus status) {
        return status.blocksWorkspaceEdit() || RunStatus.gateWaitStatuses().contains(status);
    }

    private void cleanRun(
            RunCleanupCandidate run,
            WorkspaceCleanupReason reason,
            String triggeredBy,
            Instant now,
            List<RunWorkspaceCleanupLogEntity> logEntries
    ) {
        if (run.benchmarkProtected()) return;
        // размер меряем вне лока: read-only обход дерева не должен держать per-run лок
        // (метрика байтов, неточность при гонке приемлема)
        long sizeBytes = measureRunSize(run);
        // per-run лок сериализует зачистку с retry/gate-решениями по тому же рану
        runWorkflowLockService.withLock(run.id(), () -> cleanRunLocked(run, reason, triggeredBy, now, logEntries, sizeBytes));
    }

    private long measureRunSize(RunCleanupCandidate run) {
        try {
            Path runRoot = runWorkspacePaths.resolveRunRoot(run.workspaceRoot(), run.id());
            if (!run.id().toString().equals(runRoot.getFileName().toString())
                    || !workspacePort.exists(runRoot)
                    || !workspacePort.isDirectory(runRoot)) {
                return 0;
            }
            long sizeBytes = 0;
            for (Path child : workspacePort.listDirectChildren(runRoot)) {
                if (!RUN_SCOPE_DIR.equals(child.getFileName().toString())) {
                    sizeBytes += measureSize(child);
                }
            }
            // FR-005: объём привязанных к рану home-записей данных агента входит в sizeBytes
            // (пусто до верификации layout — R1/Q1). Порог low-space остаётся по тому
            // workspace_root (решение Q2/A4).
            sizeBytes += measureHomeSize(runRoot);
            return sizeBytes;
        } catch (IOException | UncheckedIOException ex) {
            log.debug("workspace_cleanup_size_measure_failed run_id={}", run.id(), ex);
            return 0;
        }
    }

    private void cleanRunLocked(
            RunCleanupCandidate run,
            WorkspaceCleanupReason reason,
            String triggeredBy,
            Instant now,
            List<RunWorkspaceCleanupLogEntity> logEntries,
            long sizeBytes
    ) {
        if (continuationTx != null
                && !continuationTxPendingFree(run.id())) {
            log.info("workspace_cleanup_skip_debug_continuation run_id={}", run.id());
            return;
        }
        Path runRoot = runWorkspacePaths.resolveRunRoot(run.workspaceRoot(), run.id());
        if (!run.id().toString().equals(runRoot.getFileName().toString())) {
            log.warn("workspace_cleanup_run_root_mismatch run_id={} root={}", run.id(), runRoot);
            return;
        }
        if (!workspacePort.exists(runRoot) || !workspacePort.isDirectory(runRoot)) {
            return;
        }
        // статус перечитан ДО лока: под локом рана мог продолжить (гейт-решение, промоушен)
        RunStatus currentStatus = runRepository.findStatusById(run.id()).orElse(null);
        if (currentStatus == null) {
            return;
        }
        if (reason == WorkspaceCleanupReason.AGE && currentStatus == RunStatus.RUNNING) {
            log.info("workspace_cleanup_skip_running_locked run_id={}", run.id());
            return;
        }
        if (reason == WorkspaceCleanupReason.LOW_SPACE && resumableInWorkspace(currentStatus)) {
            log.info("workspace_cleanup_skip_resumable_locked run_id={} status={}", run.id(), currentStatus);
            return;
        }
        try {
            List<Path> deletable = new ArrayList<>();
            for (Path child : workspacePort.listDirectChildren(runRoot)) {
                if (!RUN_SCOPE_DIR.equals(child.getFileName().toString())) {
                    deletable.add(child);
                }
            }
            if (deletable.isEmpty()) {
                return;
            }
            // пометка ДО удаления: крах посреди удаления не должен оставлять ран
            // очищенным на диске, но без cleared_at (ретрай останется разрешён)
            if (!runRepository.markCleared(run.id(), now)) {
                log.info("workspace_cleanup_skip_protected_or_cleared run_id={}", run.id());
                return;
            }
            discardLocalSnapshots(run, runRoot, reason);
            for (Path child : deletable) {
                deleteRecursively(child);
            }
            // FR-003/FR-004: зачистка привязанных к рану home-записей данных агента — часть
            // «зачистить ран целиком», выполняется под тем же per-run локом и только для рана,
            // уже прошедшего все гейты. Идемпотентна и fail-closed; сбой не отменяет cleared.
            cleanAgentHome(runRoot);
            RunWorkspaceCleanupLogEntity entry = RunWorkspaceCleanupLogEntity.builder()
                    .id(UUID.randomUUID())
                    .cleanedAt(now)
                    .runId(run.id())
                    .runStatus(currentStatus)
                    .reason(reason)
                    .triggeredBy(triggeredBy)
                    .sizeBytes(sizeBytes)
                    .build();
            logEntries.add(entry);
            // пишем сразу после удаления рана: крэш прохода не должен терять записи
            cleanupLogRepository.saveAll(List.of(entry));
        } catch (IOException | UncheckedIOException ex) {
            log.warn("workspace_cleanup_run_failed run_id={}", run.id(), ex);
        }
    }

    private boolean continuationTxPendingFree(UUID runId) {
        try {
            continuationTx.requireNoPendingGitRestore(runId);
            return true;
        } catch (ru.hgd.sdlc.domain.shared.ConflictException ex) {
            return false;
        }
    }

    private void discardLocalSnapshots(RunCleanupCandidate candidate, Path runRoot, WorkspaceCleanupReason reason) {
        List<FailureSnapshotOperationEntity> unresolved = failureSnapshots.findUnresolvedByRunId(candidate.id());
        if (unresolved.isEmpty()) {
            return;
        }
        RunEntity run = runRepository.findById(candidate.id()).orElse(null);
        Map<String, RunRepositoryEntity> bindings = new HashMap<>();
        for (RunRepositoryEntity binding : runRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(candidate.id())) {
            bindings.put(binding.getAlias(), binding);
        }
        for (FailureSnapshotOperationEntity operation : unresolved) {
            Map<String, Object> states = new LinkedHashMap<>(json.parseMap(operation.getRepositoryStatesJson()));
            List<FailureSnapshotTxService.DiscardedPin> pins = new ArrayList<>();
            int pushed = 0;
            for (var entry : states.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> original)) {
                    throw new IllegalStateException("Invalid failure snapshot repository state");
                }
                Map<String, Object> state = new LinkedHashMap<>();
                original.forEach((key, value) -> state.put(key.toString(), value));
                String status = string(state.get("status"));
                String sha = string(state.get("snapshot_sha"));
                if (sha == null && ("PENDING".equals(status) || "CAPTURING".equals(status))) {
                    RunRepositoryEntity binding = bindings.get(entry.getKey());
                    if (run != null && binding != null) {
                        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(candidate.id(), entry.getKey(),
                                runRoot.resolve(entry.getKey()), binding.getRepoUrl(), binding.getTargetBranch(),
                                binding.getWorkBranch(), binding.getBaseHeadSha());
                        try {
                            var pin = failureSnapshotGit.findPinnedSnapshotLocally(run, repository, operation.getId());
                            if (pin.isPresent()) {
                                sha = pin.get().snapshotSha();
                                state.put("source_head_sha", pin.get().sourceHeadSha());
                                state.put("snapshot_sha", sha);
                            }
                        } catch (RuntimeException ex) {
                            log.warn("workspace_cleanup_pin_reconcile_failed run_id={} operation_id={} alias={}",
                                    candidate.id(), operation.getId(), entry.getKey(), ex);
                        }
                    }
                }
                if ("PUSHED".equals(status)) {
                    pushed++;
                } else if (sha != null) {
                    state.put("status", "FAILED");
                    state.put("push_status", "FAILED");
                    state.put("error_code", reason == WorkspaceCleanupReason.AGE
                            ? "LOCAL_SNAPSHOT_EXPIRED" : "LOCAL_SNAPSHOT_DISCARDED_LOW_SPACE");
                    pins.add(new FailureSnapshotTxService.DiscardedPin(entry.getKey(), sha));
                } else if ("PENDING".equals(status) || "CAPTURING".equals(status)) {
                    state.put("status", "FAILED");
                    state.put("push_status", "FAILED");
                    state.put("error_code", "CAPTURE_INTERRUPTED");
                }
                entry.setValue(state);
            }
            FailureSnapshotStatus status = pushed == states.size() && pushed > 0
                    ? FailureSnapshotStatus.SUCCEEDED
                    : pushed > 0 ? FailureSnapshotStatus.PARTIAL : FailureSnapshotStatus.FAILED;
            failureSnapshotTx.discardLocal(operation, json.toJson(states), status, reason, pins);
        }
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private long measureSize(Path path) throws IOException {
        if (!workspacePort.isDirectory(path)) {
            return workspacePort.size(path);
        }
        long total = 0;
        for (Path descendant : workspacePort.listDescendantsReverse(path)) {
            if (workspacePort.exists(descendant) && !workspacePort.isDirectory(descendant)) {
                total += workspacePort.size(descendant);
            }
        }
        return total;
    }

    private void deleteRecursively(Path path) throws IOException {
        for (Path descendant : workspacePort.listDescendantsReverse(path)) {
            workspacePort.deleteIfExists(descendant);
        }
        workspacePort.deleteIfExists(path);
    }

    // FR-003/FR-005/FR-008: удаляет привязанные к рану home-записи данных агента. Идемпотентно
    // (отсутствие записей — штатно) и fail-closed (см. safeHomeTarget); сбой одной записи не
    // прерывает зачистку рана — ран остаётся cleared (D5).
    private void cleanAgentHome(Path runRoot) {
        for (Path entry : agentHomeEntries(runRoot)) {
            try {
                deleteRecursively(entry);
            } catch (IOException | UncheckedIOException ex) {
                log.warn("workspace_cleanup_agent_home_failed run_root={} entry={}", runRoot, entry, ex);
            }
        }
    }

    // Вычисляет привязанные к рану home-записи данных агента (D4). Реальные корни данных и
    // правила именования привязанных записей (санитизация пути cwd) требует эмпирической
    // верификации layout (задача R1, открытый вопрос Q1). До верификации CodingAgents.homeDataDirs
    // пуст и runBoundHomeEntries не объявляет записей — список пуст (fail-closed).
    private List<Path> agentHomeEntries(Path runRoot) {
        List<Path> entries = new ArrayList<>();
        Path home = Path.of(System.getProperty("user.home")).toAbsolutePath().normalize();
        for (String agent : CodingAgents.SUPPORTED) {
            for (CodingAgents.AgentDataDir dir : CodingAgents.homeDataDirs(agent)) {
                Path declaredRoot = home.resolve(dir.relativeDir()).toAbsolutePath().normalize();
                for (Path candidate : runBoundHomeEntries(agent, declaredRoot, runRoot)) {
                    Path safe = safeHomeTarget(declaredRoot, candidate);
                    if (safe == null) {
                        log.warn("workspace_cleanup_agent_home_skip run_root={} candidate={}", runRoot, candidate);
                        continue;
                    }
                    if (workspacePort.exists(safe)) {
                        entries.add(safe);
                    }
                }
            }
        }
        return entries;
    }

    // Точка расширения R1: по правилу санитизации пути cwd агента вычисляет подкаталог(ы)
    // declaredRoot, принадлежащие этому рану. До верификации layout (Q1) правило не определено —
    // привязанных записей не объявляем.
    private List<Path> runBoundHomeEntries(String agent, Path declaredRoot, Path runRoot) {
        return List.of();
    }

    // Fail-closed (FR-006): candidate обязан нормализованно лежать строго внутри declaredRoot
    // и быть обычным каталогом без симлинка. Иначе — null (пропуск, без удаления).
    Path safeHomeTarget(Path declaredRoot, Path candidate) {
        if (declaredRoot == null || candidate == null) {
            return null;
        }
        Path root = declaredRoot.toAbsolutePath().normalize();
        Path target = candidate.toAbsolutePath().normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            return null;
        }
        if (!workspacePort.isRegularDirectoryNoFollow(target)) {
            return null;
        }
        return target;
    }

    private long measureHomeSize(Path runRoot) {
        long total = 0;
        for (Path entry : agentHomeEntries(runRoot)) {
            try {
                total += measureSize(entry);
            } catch (IOException | UncheckedIOException ex) {
                log.debug("workspace_cleanup_agent_home_size_failed entry={}", entry, ex);
            }
        }
        return total;
    }
}
