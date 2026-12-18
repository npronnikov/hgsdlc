package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionArea;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionArea.Deletion;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionStore;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionStore.Candidate;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.result.CleanupWorkspaceResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public class OwnedRunWorkspaceRetention {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunWorkspaceRetention.class);
    private static final long BYTES_PER_GB = 1024L * 1024L * 1024L;

    private final WorkerRegistrationSession session;
    private final WorkerRegistryRepository registry;
    private final RunActivityRegistry activities;
    private final OwnedWorkspaceRetentionStore store;
    private final OwnedWorkspaceRetentionArea area;
    private final WorkspaceRetentionSettings settings;
    private final DiskSpacePort disks;
    private final ClockPort clock;
    private final RunWorkspaceCleanupLogRepository logs;
    private final TransactionTemplate claimTransaction;
    private final AtomicBoolean cleaningFiles = new AtomicBoolean();

    public OwnedRunWorkspaceRetention(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            RunActivityRegistry activities, OwnedWorkspaceRetentionStore store, OwnedWorkspaceRetentionArea area,
            WorkspaceRetentionSettings settings, DiskSpacePort disks, ClockPort clock,
            RunWorkspaceCleanupLogRepository logs, PlatformTransactionManager transactions) {
        this.session = session;
        this.registry = registry;
        this.activities = activities;
        this.store = store;
        this.area = area;
        this.settings = settings;
        this.disks = disks;
        this.clock = clock;
        this.logs = logs;
        this.claimTransaction = new TransactionTemplate(transactions);
        claimTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        claimTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CleanupWorkspaceResult cleanup(String actor, boolean onlyWhenLowDisk) {
        if (!cleaningFiles.compareAndSet(false, true)) {
            return skipped();
        }
        var pending = new ArrayList<Candidate>();
        CleanupWorkspaceResult files;
        Retention retention;
        Instant now;
        try {
            if (!canUseWorkspace()) return skipped();
            long minimumFree = settings.getDiskMinFreeGb() * BYTES_PER_GB;
            if (onlyWhenLowDisk && (minimumFree <= 0 || !belowLimit(minimumFree))) return skipped();
            now = clock.now();
            retention = new Retention(now.minus(settings.getWorkspaceRetentionDaysTerminal(), ChronoUnit.DAYS),
                    now.minus(settings.getWorkspaceRetentionDaysActive(), ChronoUnit.DAYS));
            files = cleanupFiles(actor, now, retention, minimumFree, pending);
        } finally {
            cleaningFiles.set(false);
        }
        // Never hold the disk cleanup lock across ACP calls. Reclaim each Run under a fresh permit.
        if (onlyWhenLowDisk || pending.isEmpty()) return files;
        int cleaned = files.deletedRunCount();
        for (Candidate candidate : pending) {
            if (!canUseWorkspace()) break;
            // A committed cleared_at qualifies for an AGE retry. The marker retains the original reason.
            if (clean(candidate, actor, WorkspaceCleanupReason.AGE, now, retention, true)
                    .filter(Deletion::complete).isPresent()) cleaned++;
        }
        return new CleanupWorkspaceResult(cleaned, files.bytesFreed());
    }

    private CleanupWorkspaceResult cleanupFiles(String actor, Instant now, Retention retention, long minimumFree,
            List<Candidate> pending) {
        var candidates = store.findCandidates(session.identity().workerId());
        int cleaned = 0;
        long bytes = 0;
        for (Candidate candidate : candidates) {
            if (retention.expired(candidate)) {
                var removed = clean(candidate, actor, WorkspaceCleanupReason.AGE, now, retention, false);
                if (removed.isPresent()) {
                    if (removed.get().complete()) cleaned++;
                    else pending.add(candidate);
                    bytes += removed.get().freedNow();
                }
            }
        }
        if (minimumFree > 0) {
            for (Candidate candidate : candidates.stream().filter(row -> row.status().isTerminal())
                    .sorted(Comparator.comparing(Candidate::lastActivity)).toList()) {
                // AGE already attempted these candidates, including pending session cleanup.
                if (retention.expired(candidate)) continue;
                if (!belowLimit(minimumFree)) {
                    break;
                }
                var removed = clean(candidate, actor, WorkspaceCleanupReason.LOW_SPACE, now, retention, false);
                if (removed.isPresent()) {
                    if (removed.get().complete()) cleaned++;
                    else pending.add(candidate);
                    bytes += removed.get().freedNow();
                }
            }
        }
        if (canUseWorkspace()) {
            logs.deleteByCleanedAtBefore(now.minus(90, ChronoUnit.DAYS));
        }
        return new CleanupWorkspaceResult(cleaned, bytes);
    }

    private boolean belowLimit(long minimumFree) {
        return canUseWorkspace() && disks.of(area.root()).usableBytes() < minimumFree;
    }

    private Optional<Deletion> clean(Candidate candidate, String actor, WorkspaceCleanupReason reason,
            Instant now, Retention retention, boolean sessionsOnly) {
        Path expected = RunWorkspaceRoot.resolve(area.root(), candidate.runId());
        if (!expected.toString().equals(candidate.workspacePath())) {
            return Optional.empty();
        }
        try (var permit = activities.tryBeginCleanup(candidate.runId())) {
            if (permit == null || !canUseWorkspace() || !area.noNativeWriters(candidate.runId())) {
                return Optional.empty();
            }
            var directory = area.openRun(candidate.runId());
            if (directory.isEmpty()) {
                return Optional.empty();
            }
            try (var contents = directory.orElseThrow()) {
                boolean hasContents = contents.hasContentsToDelete();
                if (!hasContents && candidate.clearedAt() == null) {
                    return Optional.empty();
                }
                var claimed = Objects.requireNonNull(claimTransaction.execute(status ->
                        claim(candidate, reason, now, retention, hasContents && !sessionsOnly)));
                if (claimed.isEmpty() || !canUseWorkspace() || !area.noNativeWriters(candidate.runId())) {
                    return Optional.empty();
                }
                var deletion = sessionsOnly ? contents.deleteSessions(this::canUseWorkspace)
                        : contents.deleteContents(this::canUseWorkspace, reason);
                if (!deletion.complete()) return Optional.of(deletion);
                if (!canUseWorkspace() || !area.noNativeWriters(candidate.runId())) return Optional.empty();
                logs.saveAll(List.of(RunWorkspaceCleanupLogEntity.builder().id(UUID.randomUUID())
                        .cleanedAt(clock.now()).runId(candidate.runId()).runStatus(claimed.orElseThrow().status())
                        .sizeBytes(deletion.totalBytes()).reason(deletion.reason()).triggeredBy(actor).build()));
                try {
                    contents.finishCleanup(this::canUseWorkspace);
                } catch (IOException | RuntimeException ex) {
                    log.warn("Failed to remove completed cleanup marker run_id={}", candidate.runId(), ex);
                }
                return Optional.of(deletion);
            }
        } catch (IOException | UncheckedIOException ex) {
            log.warn("owned_workspace_retention_failed run_id={} worker_id={}", candidate.runId(),
                    session.identity().workerId(), ex);
            return Optional.empty();
        }
    }

    private Optional<Candidate> claim(Candidate selected, WorkspaceCleanupReason reason, Instant now,
            Retention retention, boolean hasContents) {
        // Registry row precedes the Run row in the owned transition lock order.
        if (!registry.lockCurrentIncarnation(session.identity()) || !currentRegistration()) {
            return Optional.empty();
        }
        return store.lockCandidate(session.identity().workerId(), selected.runId(), selected.workspacePath())
                .filter(row -> reason == WorkspaceCleanupReason.AGE ? retention.expired(row) : row.status().isTerminal())
                .filter(row -> row.clearedAt() != null || (hasContents && store.markCleared(row.runId(), now)));
    }

    private boolean canUseWorkspace() {
        return !Thread.currentThread().isInterrupted() && session.canAccessOwnedWorkspace() && area.mounted()
                && currentRegistration();
    }

    private boolean currentRegistration() {
        return registry.findByWorkerId(session.identity().workerId())
                .filter(row -> row.registration().identity().equals(session.identity())
                        && row.registration().workspaceRoot().equals(area.root().toString())
                        && (row.state() == State.READY || row.state() == State.DRAINING))
                .isPresent();
    }

    private static CleanupWorkspaceResult skipped() {
        return new CleanupWorkspaceResult(0, 0, true);
    }

    private record Retention(Instant terminalCutoff, Instant inactiveCutoff) {
        boolean expired(Candidate candidate) {
            return candidate.clearedAt() != null
                    || candidate.lastActivity().isBefore(candidate.status().isTerminal() ? terminalCutoff : inactiveCutoff);
        }
    }
}
