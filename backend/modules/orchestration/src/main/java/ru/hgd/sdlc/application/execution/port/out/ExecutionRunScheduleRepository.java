package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExecutionRunScheduleRepository {
    RunScheduleEntity save(RunScheduleEntity schedule);

    RunScheduleEntity saveAndFlush(RunScheduleEntity schedule);

    List<RunScheduleEntity> saveAll(List<RunScheduleEntity> schedules);

    Optional<RunScheduleEntity> findById(UUID id);

    Optional<RunScheduleEntity> findByIdForUpdate(UUID id);

    Optional<RunScheduleEntity> findByIdAndProjectTeamId(UUID id, UUID teamId);

    List<RunScheduleEntity> findAllByOrderByCreatedAtDesc();

    List<RunScheduleEntity> findByProjectTeamIdOrderByCreatedAtDesc(UUID teamId);

    List<RunScheduleEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<RunScheduleEntity> findByLastRunIdIn(Collection<UUID> runIds);

    void delete(RunScheduleEntity schedule);

    void deleteById(UUID id);

    boolean existsById(UUID id);

    int updateLastRunStatusIfLastRunMatches(UUID scheduleId, UUID runId, String lastRunStatus, Instant updatedAt);
}
