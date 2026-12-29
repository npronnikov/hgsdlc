package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.port.in.GateRunLookup;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionGateInstanceRepository extends GateRunLookup {
    Optional<GateInstanceEntity> findById(UUID id);

    Optional<GateInstanceEntity> findByNodeExecutionIdAndClarificationTurn(UUID executionId, int turn);

    Optional<GateInstanceEntity> findByIdAndProjectTeamId(UUID id, UUID teamId);

    /** Shared lifecycle guard. Must be acquired in an outer transaction before slot access. */
    Optional<GateInstanceEntity> findByIdForShare(UUID id);

    /** Exclusive lifecycle guard. Lock order: gate, then cycle, then slot. */
    Optional<GateInstanceEntity> findByIdForUpdate(UUID id);

    GateInstanceEntity save(GateInstanceEntity gate);

    Optional<GateInstanceEntity> findFirstByRunIdAndStatusInOrderByOpenedAtDesc(
            UUID runId,
            Collection<GateStatus> statuses
    );

    List<GateInstanceEntity> findLatestByRunIdInAndStatusIn(Collection<UUID> runIds, Collection<GateStatus> statuses);

    /** A null reviewer role keeps a current gate with no pending review slots in the result. */
    record GateReviewerRow(GateInstanceEntity gate, TeamRole reviewerRole, UUID reviewerUserId) {}

    List<GateReviewerRow> findLatestWithPendingReviewers(Collection<UUID> runIds, Collection<GateStatus> statuses);

    long countByStatusIn(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByStatusInOrderByOpenedAtAsc(Collection<GateStatus> statuses);

    List<GateInstanceEntity> findByStatusInAndProjectTeamIdOrderByOpenedAtAsc(
            Collection<GateStatus> statuses,
            UUID teamId
    );

    List<GateInstanceEntity> findByRunIdOrderByOpenedAtDesc(UUID runId);

    List<GateInstanceEntity> findByRunIdInOrderByOpenedAtDesc(Collection<UUID> runIds);

    void deleteByRunIdIn(Collection<UUID> runIds);
}
