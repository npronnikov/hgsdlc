package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.execution.RunStartFailure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Orchestrator for run purging — deliberately NOT transactional (transaction audit, defect
 * H3): the only DB writes happen inside {@link RunCleanupTxService#purgeRunData} (one short
 * commit). DB2 sends physical cleanup to the workspace owner. Legacy recursive deletion runs
 * after that commit, best-effort per directory. Deleting minutes-long git clones inside the transaction used to hold a pool
 * connection, and an IOException rolled the rows back over directories already gone —
 * leaving DB rows pointing at vanished workspaces without the cleared_at marker.
 */
@Service
@RequiredArgsConstructor
public class RunCleanupService {
    private static final Logger log = LoggerFactory.getLogger(RunCleanupService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunCleanupTxService runCleanupTxService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final ClockPort clockPort;
    private final RunExternalGateBindingRepository externalGateBindingRepository;

    public PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command) {
        if (command == null || command.deleteBefore() == null) {
            throw new ValidationException("delete_before is required");
        }

        List<RunEntity> purgeableRuns = runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(command.deleteBefore())
                .stream()
                .filter(this::isPurgeable)
                .toList();
        purgeableRuns = runCleanupTxService.excludePinnedRuns(purgeableRuns);
        int protectedCount = (int) purgeableRuns.stream().filter(RunEntity::isBenchmarkProtected).count();
        List<RunEntity> candidateRuns = purgeableRuns.stream()
                .filter(run -> command.includeBenchmarkRuns() || !run.isBenchmarkProtected())
                .toList();
        if (candidateRuns.isEmpty()) {
            return new PurgeRunsBeforeResult(0, 0, protectedCount);
        }
        List<UUID> runIds = candidateRuns.stream().map(RunEntity::getId).toList();
        boolean ownedCleanup = runCleanupTxService.usesOwnedCleanupQueue();
        List<UUID> gateIds = ownedCleanup ? List.of()
                : gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(runIds).stream()
                        .map(GateInstanceEntity::getId).toList();
        List<Path> workspaceDirectories = ownedCleanup
                ? candidateRuns.stream().map(RunCleanupTxService::storedWorkspacePath).distinct().toList()
                : resolveWorkspaceDirectories(candidateRuns);

        PurgeRunsBeforeResult result = new PurgeRunsBeforeResult(
                candidateRuns.size(),
                workspaceDirectories.size(),
                protectedCount
        );
        if (command.dryRun()) {
            return result;
        }

        runCleanupTxService.purgeRunData(runIds, gateIds, clockPort.now(), command.includeBenchmarkRuns(), command.requestedBy());
        if (!ownedCleanup) {
            deleteDirectoriesBestEffort(workspaceDirectories);
        }
        return result;
    }

    /**
     * Only finished, non-recoverable runs: an active run (RUNNING/QUEUED/gate waits) can have
     * a live agent process writing into its workspace — purging it mid-flight was the
     * realistic DirectoryNotEmptyException trigger. Keep recoverable CRASHED runs; a failed
     * start or deleted adapter makes recovery impossible and permits the existing purge.
     */
    private boolean isPurgeable(RunEntity run) {
        if (run.getExternalGateRetryReservedAt() != null) return false;
        RunStatus status = run.getStatus();
        return status == RunStatus.COMPLETED || status == RunStatus.FAILED || status == RunStatus.CANCELLED
                || (status == RunStatus.CRASHED
                    && (RunStartFailure.isNonRecoverable(run.getErrorCode())
                        || externalGateBindingRepository.existsByRunIdAndDeletedAdapter(run.getId())));
    }

    private List<Path> resolveWorkspaceDirectories(List<RunEntity> runs) {
        Map<Path, Boolean> unique = new LinkedHashMap<>();
        for (RunEntity run : runs) {
            Path path = runWorkspacePaths.resolveRunWorkspaceRoot(run);
            if (path != null && workspacePort.exists(path) && workspacePort.isDirectory(path)) {
                unique.put(path, Boolean.TRUE);
            }
        }
        return List.copyOf(unique.keySet());
    }

    /**
     * Best-effort AFTER the rows are committed: a directory that fails to delete leaves an
     * orphaned folder with no DB rows — harmless for data integrity, but NOT retried later
     * (purge candidates are derived from run rows that no longer exist), so it leaks disk
     * until removed manually. Throwing here used to fail the whole request after
     * irreversible FS damage — the reverse order was the critical defect, this leak is the
     * accepted trade-off.
     */
    private void deleteDirectoriesBestEffort(Collection<Path> directories) {
        for (Path directory : directories) {
            try {
                if (!workspacePort.exists(directory)) {
                    continue;
                }
                if (!workspacePort.isDirectory(directory)) {
                    workspacePort.deleteIfExists(directory);
                    continue;
                }
                for (Path descendant : workspacePort.listDescendantsReverse(directory)) {
                    workspacePort.deleteIfExists(descendant);
                }
                workspacePort.deleteIfExists(directory);
            } catch (IOException | RuntimeException ex) {
                log.warn("run purge: workspace directory left behind path={} reason={}", directory, ex.getMessage());
            }
        }
    }
}
