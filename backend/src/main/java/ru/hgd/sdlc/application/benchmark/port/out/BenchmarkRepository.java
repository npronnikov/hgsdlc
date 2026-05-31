package ru.hgd.sdlc.application.benchmark.port.out;

import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BenchmarkRepository {
    BenchmarkCaseEntity saveCase(BenchmarkCaseEntity benchmarkCaseEntity);

    Optional<BenchmarkCaseEntity> findCaseById(UUID caseId);

    boolean existsCaseById(UUID caseId);

    void deleteCaseById(UUID caseId);

    List<BenchmarkCaseEntity> findAllCasesByOrderByCreatedAtDesc();

    BenchmarkRunEntity saveRun(BenchmarkRunEntity benchmarkRunEntity);

    Optional<BenchmarkRunEntity> findRunById(UUID runId);

    List<BenchmarkRunEntity> findRunsByCaseIdOrderByCreatedAtDesc(UUID caseId);

    List<BenchmarkRunEntity> findAllRunsByOrderByCreatedAtDesc();

    void deleteRunsByCaseId(UUID caseId);

    List<BenchmarkRunEntity> findReferencedByRunIds(Collection<UUID> runIds);

    void deleteRuns(List<BenchmarkRunEntity> benchmarkRuns);
}
