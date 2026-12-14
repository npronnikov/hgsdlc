package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalGateExecutionRepository {
    ExternalGateExecutionEntity save(ExternalGateExecutionEntity entity);

    Optional<ExternalGateExecutionEntity> findById(UUID id);

    Optional<ExternalGateExecutionEntity> findByIdForUpdate(UUID id);

    Optional<ExternalGateExecutionEntity> findByNodeExecutionId(UUID nodeExecutionId);

    List<ExternalGateExecutionEntity> findClaimableDispatch(Instant now);

    List<ExternalGateExecutionEntity> findDuePolls(Instant now);

    List<ExternalGateExecutionEntity> findExpired(List<ExternalGateExecutionStatus> statuses, Instant now);

    List<ExternalGateExecutionEntity> findByStatusIn(List<ExternalGateExecutionStatus> statuses);

    List<ExternalGateExecutionEntity> findStuckResolving(Instant cutoff);

    /** RESOLVED-гейты, чей ран так и не ушёл из WAITING_EXTERNAL_GATE: процесс
     *  умер между транзакцией статуса и транзакцией перехода (см. свип воркера). */
    List<ExternalGateExecutionEntity> findResolvedWithoutTransition(Instant finishedBefore);

    List<ExternalGateExecutionEntity> findByRunId(UUID runId);
}
