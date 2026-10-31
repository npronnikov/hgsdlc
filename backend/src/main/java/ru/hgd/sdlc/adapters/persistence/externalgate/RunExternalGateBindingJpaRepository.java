package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunExternalGateBindingJpaRepository extends JpaRepository<RunExternalGateBindingEntity, UUID> {
    Optional<RunExternalGateBindingEntity> findByRunIdAndNodeId(UUID runId, String nodeId);

    List<RunExternalGateBindingEntity> findByRunId(UUID runId);

    boolean existsByAdapterId(String adapterId);

    @Query("select count(b) > 0 from RunExternalGateBindingEntity b, RunEntity r "
            + "where b.adapterId = :adapterId and b.runId = r.id "
            + "and (r.status in :statuses or r.externalGateRetryReservedAt is not null)")
    boolean existsByAdapterIdAndRunStatusIn(@Param("adapterId") String adapterId,
            @Param("statuses") List<RunStatus> statuses);

    @Query("select count(b) > 0 from RunExternalGateBindingEntity b, ExternalAdapterConfigEntity a "
            + "where b.runId = :runId and b.adapterId = a.id and a.deletedAt is not null")
    boolean existsByRunIdAndDeletedAdapter(@Param("runId") UUID runId);
}
