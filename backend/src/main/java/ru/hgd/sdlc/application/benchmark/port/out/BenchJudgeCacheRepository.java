package ru.hgd.sdlc.application.benchmark.port.out;

import ru.hgd.sdlc.domain.benchmark.BenchJudgeCacheEntity;

import java.util.Optional;

public interface BenchJudgeCacheRepository {
    BenchJudgeCacheEntity save(BenchJudgeCacheEntity entry);

    Optional<BenchJudgeCacheEntity> findByTaskHashAndJudgeFlow(String taskHash, String judgeFlow);

    /** Инвалидация при ручном перезапуске судьи. */
    void deleteByTaskHashAndJudgeFlow(String taskHash, String judgeFlow);
}
