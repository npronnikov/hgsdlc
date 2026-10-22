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
}
