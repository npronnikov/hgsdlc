package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface RunScheduleJpaRepository extends JpaRepository<RunScheduleEntity, UUID> {
    List<RunScheduleEntity> findAllByOrderByCreatedAtDesc();

    List<RunScheduleEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<RunScheduleEntity> findByStatusAndNextFireAtLessThanEqualOrderByNextFireAtAsc(
            RunScheduleStatus status,
            Instant now,
            Pageable pageable
    );

    List<RunScheduleEntity> findByStatusAndQueueOnePendingTrueOrderByUpdatedAtAsc(
            RunScheduleStatus status,
            Pageable pageable
    );
}
