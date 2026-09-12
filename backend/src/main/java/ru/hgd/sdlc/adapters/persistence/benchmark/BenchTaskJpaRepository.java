package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BenchTaskJpaRepository extends JpaRepository<BenchTaskEntity, UUID> {
    List<BenchTaskEntity> findByProjectId(UUID projectId);

    Optional<BenchTaskEntity> findByProjectIdAndTaskKey(UUID projectId, String taskKey);

    List<BenchTaskEntity> findByIdIn(Collection<UUID> ids);

    @Query("select t.projectId as projectId, count(t) as taskCount from BenchTaskEntity t group by t.projectId")
    List<TaskCountRow> countPerProject();

    interface TaskCountRow {
        UUID getProjectId();

        long getTaskCount();
    }
}
