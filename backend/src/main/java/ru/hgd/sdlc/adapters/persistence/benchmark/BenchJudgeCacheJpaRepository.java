package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.benchmark.BenchJudgeCacheEntity;

import java.util.Optional;
import java.util.UUID;

public interface BenchJudgeCacheJpaRepository extends JpaRepository<BenchJudgeCacheEntity, UUID> {
    Optional<BenchJudgeCacheEntity> findByTaskHashAndJudgeFlow(String taskHash, String judgeFlow);

    void deleteByTaskHashAndJudgeFlow(String taskHash, String judgeFlow);
}
