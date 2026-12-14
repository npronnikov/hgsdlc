package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExternalGateExecutionJpaRepository extends JpaRepository<ExternalGateExecutionEntity, UUID> {

    @Query("select e from ExternalGateExecutionEntity e"
            + " where e.status = ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.DISPATCH_PENDING"
            + " and (e.nextDispatchAt is null or e.nextDispatchAt <= :now)"
            + " order by e.startedAt asc")
    List<ExternalGateExecutionEntity> findClaimableDispatch(@Param("now") Instant now);

    List<ExternalGateExecutionEntity> findByStatusAndCompletionModeAndNextPollAtLessThanEqual(
            ExternalGateExecutionStatus status,
            ExternalGateCompletionMode completionMode,
            Instant now);

    List<ExternalGateExecutionEntity> findByStatusInAndDeadlineAtLessThanEqual(
            List<ExternalGateExecutionStatus> statuses,
            Instant now);

    List<ExternalGateExecutionEntity> findByRunIdOrderByStartedAtDesc(UUID runId);

    Optional<ExternalGateExecutionEntity> findByNodeExecutionId(UUID nodeExecutionId);

    List<ExternalGateExecutionEntity> findByStatusIn(List<ExternalGateExecutionStatus> statuses);

    List<ExternalGateExecutionEntity> findByStatusAndUpdatedAtBefore(
            ExternalGateExecutionStatus status,
            Instant cutoff);

    /**
     * P0/P1-целостность: терминальный гейт (RESOLVED/TIMED_OUT/FAILED), чей ран
     * остался в WAITING_EXTERNAL_GATE. Статус гейта (completeResolved/markTimedOut/
     * markFailed) и переход рана пишутся разными транзакциями; смерть процесса
     * между ними без этого свипа оставляла ран в ожидании навсегда.
     *
     * Корреляция с текущей попыткой: у рана может быть несколько гейтов (binding
     * per node; rework = новая node_execution и новый execution), поэтому свип
     * берёт только ПОСЛЕДНЮЮ попытку рана — гейт, для которого нет гейта того же
     * рана, стартовавшего позже. Терминальные гейты прошлых попыток и других
     * узлов игнорируются, иначе recovery терминировало бы здоровый ран,
     * ждущий живой гейт.
     */
    @org.springframework.data.jpa.repository.Query("""
            select e from ExternalGateExecutionEntity e
            where e.status in (
                  ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.RESOLVED,
                  ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.TIMED_OUT,
                  ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.FAILED)
              and e.finishedAt <= :finishedBefore
              and exists (
                select r.id from ru.hgd.sdlc.domain.execution.RunEntity r
                where r.id = e.runId
                  and r.status = ru.hgd.sdlc.domain.execution.RunStatus.WAITING_EXTERNAL_GATE
              )
              and not exists (
                select later.id from ExternalGateExecutionEntity later
                where later.runId = e.runId
                  and later.startedAt > e.startedAt
              )
            """)
    List<ExternalGateExecutionEntity> findTerminalGatesWithRunStillWaiting(java.time.Instant finishedBefore);
}
