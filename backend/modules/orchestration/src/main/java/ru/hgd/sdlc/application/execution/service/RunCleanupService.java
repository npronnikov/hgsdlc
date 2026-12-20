package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.port.in.RunPurgeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository.RetentionCandidate;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Discovers purge candidates and delegates their atomic metadata deletion and durable cleanup
 * jobs to the transaction service. The workspace owner handles physical deletion after commit.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RunCleanupService implements RunPurgeUseCase {

    private static final int BATCH_SIZE = 100;

    private final ExecutionRunRepository runRepository;
    private final RunCleanupTxService runCleanupTxService;
    private final ClockPort clockPort;

    @Override
    public PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command) {
        if (command == null || command.deleteBefore() == null) {
            throw new ValidationException("delete_before is required");
        }

        List<RunEntity> purgeableRuns = runRepository.findByCreatedAtBeforeOrderByCreatedAtAsc(command.deleteBefore())
                .stream()
                .filter(runCleanupTxService::isPurgeable)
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
                .map(runCleanupTxService::storedWorkspacePath).distinct().toList();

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

    @Override
    public AgePurgeResult purgeExpired(Instant cutoff, UUID schedulerInvocationId, TransactionRunner transactions) {
        Objects.requireNonNull(cutoff);
        Objects.requireNonNull(schedulerInvocationId);
        Objects.requireNonNull(transactions);
        RetentionCandidate after = null;
        long skipped = 0;
        long failed = 0;
        try {
            while (true) {
                List<RetentionCandidate> candidates = runRepository.findRetentionCandidates(cutoff, after, BATCH_SIZE);
                if (candidates.isEmpty()) break;
                after = candidates.getLast();
                List<UUID> runIds = candidates.stream().map(RetentionCandidate::id).toList();
                try {
                    skipped += runIds.size() - purgeBatch(runIds, cutoff, schedulerInvocationId, transactions);
                } catch (ConflictException | DataIntegrityViolationException | ConcurrencyFailureException
                        | QueryTimeoutException candidateFailure) {
                    // The entire batch was rolled back. Retry individual Runs in fresh fenced transactions.
                    for (UUID runId : runIds) {
                        try {
                            skipped += 1 - purgeBatch(List.of(runId), cutoff, schedulerInvocationId, transactions);
                        } catch (ConflictException | DataIntegrityViolationException | ConcurrencyFailureException
                                | QueryTimeoutException failure) {
                            failed++;
                            log.warn("Run retention purge failed for Run {} in invocation {}", runId, schedulerInvocationId, failure);
                        }
                    }
                }
            }
        } catch (DataAccessException | TransactionException systemFailure) {
            // If the audit is also inaccessible, the exception propagates so the Scheduler can recover the invocation.
            log.warn("Run retention purge interrupted in invocation {}", schedulerInvocationId, systemFailure);
            return result(schedulerInvocationId, skipped, failed + 1);
        }
        return result(schedulerInvocationId, skipped, failed);
    }

    private int purgeBatch(List<UUID> runIds, Instant cutoff, UUID invocationId, TransactionRunner transactions) {
        return transactions.transaction(() -> runCleanupTxService.purgeExpiredBatch(runIds, clockPort.now(), cutoff, invocationId));
    }

    private AgePurgeResult result(UUID invocationId, long skipped, long failed) {
        return new AgePurgeResult(runCleanupTxService.countPurgedByInvocation(invocationId), skipped, failed, failed != 0);
    }
}
