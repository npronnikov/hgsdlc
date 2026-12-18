package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * Discovers purge candidates and delegates their atomic metadata deletion and durable cleanup
 * jobs to the transaction service. The workspace owner handles physical deletion after commit.
 */
@Service
@RequiredArgsConstructor
public class RunCleanupService implements RunPurgeUseCase {

    private final ExecutionRunRepository runRepository;
    private final RunCleanupTxService runCleanupTxService;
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
        List<Path> workspaceDirectories = candidateRuns.stream()
                .map(RunCleanupTxService::storedWorkspacePath).distinct().toList();

        PurgeRunsBeforeResult result = new PurgeRunsBeforeResult(
                candidateRuns.size(),
                workspaceDirectories.size(),
                protectedCount
        );
        if (command.dryRun()) {
            return result;
        }

        runCleanupTxService.purgeRunData(runIds, clockPort.now(), command.includeBenchmarkRuns(), command.requestedBy());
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
