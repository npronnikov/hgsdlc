package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.benchmark.BenchTaskJpaRepository.TaskCountRow;
import ru.hgd.sdlc.application.benchmark.port.out.BenchTaskRepository;
import ru.hgd.sdlc.domain.benchmark.BenchTaskEntity;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class BenchTaskRepositoryImpl implements BenchTaskRepository {
    private final BenchTaskJpaRepository repository;

    public BenchTaskRepositoryImpl(BenchTaskJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public BenchTaskEntity save(BenchTaskEntity task) {
        return repository.save(task);
    }

    @Override
    public List<BenchTaskEntity> saveAll(Iterable<BenchTaskEntity> tasks) {
        return repository.saveAll(tasks);
    }

    @Override
    public Optional<BenchTaskEntity> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public List<BenchTaskEntity> findByProjectId(UUID projectId) {
        return repository.findByProjectId(projectId);
    }

    @Override
    public Optional<BenchTaskEntity> findByProjectIdAndTaskKey(UUID projectId, String taskKey) {
        return repository.findByProjectIdAndTaskKey(projectId, taskKey);
    }

    @Override
    public List<BenchTaskEntity> findByIdIn(Collection<UUID> ids) {
        return ids == null || ids.isEmpty() ? List.of() : repository.findByIdIn(ids);
    }

    @Override
    public Map<UUID, Integer> countTasksPerProject() {
        Map<UUID, Integer> counts = new HashMap<>();
        for (TaskCountRow row : repository.countPerProject()) {
            counts.put(row.getProjectId(), (int) row.getTaskCount());
        }
        return counts;
    }

    @Override
    public void delete(BenchTaskEntity task) {
        repository.delete(task);
    }
}
