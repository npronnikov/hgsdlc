package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.domain.execution.RunStartFailure;


import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunWorkspaceCleanup;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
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
public class RunCleanupService implements RunPurgeUseCase {

    private final ExecutionRunRepository runRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final RunCleanupTxService runCleanupTxService;
    private final Optional<LegacyRunWorkspaceCleanup> legacyWorkspaceCleanup;
    private final ClockPort clockPort;
    private final RunExternalGateBindingRepository externalGateBindingRepository;

    @Override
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
        var local = ownedCleanup ? null : legacyWorkspaceCleanup.orElseThrow(() ->
                new IllegalStateException("Legacy workspace cleanup is unavailable"));
        List<UUID> gateIds = ownedCleanup ? List.of()
                : gateInstanceRepository.findByRunIdInOrderByOpenedAtDesc(runIds).stream()
                        .map(GateInstanceEntity::getId).toList();
        List<Path> workspaceDirectories = ownedCleanup
                ? candidateRuns.stream().map(RunCleanupTxService::storedWorkspacePath).distinct().toList()
                : local.resolveWorkspaceDirectories(candidateRuns);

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
            local.deleteDirectoriesBestEffort(workspaceDirectories);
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
}
