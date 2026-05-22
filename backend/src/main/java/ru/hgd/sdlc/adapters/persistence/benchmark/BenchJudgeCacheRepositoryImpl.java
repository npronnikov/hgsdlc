package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.port.out.BenchJudgeCacheRepository;
import ru.hgd.sdlc.domain.benchmark.BenchJudgeCacheEntity;

import java.util.Optional;

@Repository
@Transactional
public class BenchJudgeCacheRepositoryImpl implements BenchJudgeCacheRepository {
    private final BenchJudgeCacheJpaRepository repository;

    public BenchJudgeCacheRepositoryImpl(BenchJudgeCacheJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public BenchJudgeCacheEntity save(BenchJudgeCacheEntity entry) {
        return repository.save(entry);
    }

    @Override
    public Optional<BenchJudgeCacheEntity> findByTaskHashAndJudgeFlow(String taskHash, String judgeFlow) {
        return repository.findByTaskHashAndJudgeFlow(taskHash, judgeFlow);
    }

    @Override
    public void deleteByTaskHashAndJudgeFlow(String taskHash, String judgeFlow) {
        repository.deleteByTaskHashAndJudgeFlow(taskHash, judgeFlow);
    }
}
