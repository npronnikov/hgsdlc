package ru.hgd.sdlc.application.benchmark.port.out;

import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface BenchTaskRepository {
    BenchTaskEntity save(BenchTaskEntity task);

    List<BenchTaskEntity> saveAll(Iterable<BenchTaskEntity> tasks);

    Optional<BenchTaskEntity> findById(UUID id);

    List<BenchTaskEntity> findByProjectId(UUID projectId);

    Optional<BenchTaskEntity> findByProjectIdAndTaskKey(UUID projectId, String taskKey);

    List<BenchTaskEntity> findByIdIn(Collection<UUID> ids);

    /** Счётчики задач по project_id одним group-by (реестр проектов не тянет N+1 сущностей). */
    Map<UUID, Integer> countTasksPerProject();

    void delete(BenchTaskEntity task);
}
