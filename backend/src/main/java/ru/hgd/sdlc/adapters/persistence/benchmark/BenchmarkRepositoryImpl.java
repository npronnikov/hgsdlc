package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.benchmark.port.out.BenchmarkRepository;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class BenchmarkRepositoryImpl implements BenchmarkRepository {
    private final BenchmarkCaseJpaRepository caseRepository;
    private final BenchmarkRunJpaRepository runRepository;
    public BenchmarkRepositoryImpl(BenchmarkCaseJpaRepository caseRepository, BenchmarkRunJpaRepository runRepository) {
        this.caseRepository = caseRepository;
        this.runRepository = runRepository;
    }
    @Override
    public BenchmarkCaseEntity saveCase(BenchmarkCaseEntity benchmarkCaseEntity) {
        return caseRepository.save(benchmarkCaseEntity);
    }
    @Override
    public Optional<BenchmarkCaseEntity> findCaseById(UUID caseId) {
        return caseRepository.findById(caseId);
    }
    @Override
    public boolean existsCaseById(UUID caseId) {
        return caseRepository.existsById(caseId);
    }
    @Override
    public void deleteCaseById(UUID caseId) {
        caseRepository.deleteById(caseId);
    }
    @Override
    public List<BenchmarkCaseEntity> findAllCasesByOrderByCreatedAtDesc() {
        return caseRepository.findAllByOrderByCreatedAtDesc();
    }
    @Override
    public BenchmarkRunEntity saveRun(BenchmarkRunEntity benchmarkRunEntity) {
        return runRepository.save(benchmarkRunEntity);
    }
    @Override
    public Optional<BenchmarkRunEntity> findRunById(UUID runId) {
        return runRepository.findById(runId);
    }
    @Override
    public List<BenchmarkRunEntity> findRunsByCaseIdOrderByCreatedAtDesc(UUID caseId) {
        return runRepository.findByCaseIdOrderByCreatedAtDesc(caseId);
    }
    @Override
    public List<BenchmarkRunEntity> findAllRunsByOrderByCreatedAtDesc() {
        return runRepository.findAllByOrderByCreatedAtDesc();
    }
    @Override
    public void deleteRunsByCaseId(UUID caseId) {
        runRepository.deleteByCaseId(caseId);
    }

    @Override
    public List<BenchmarkRunEntity> findReferencedByRunIds(Collection<UUID> runIds) {
        return runIds == null || runIds.isEmpty() ? List.of() : runRepository.findReferencedByRunIds(runIds);
    }

    @Override
    public void deleteRuns(List<BenchmarkRunEntity> benchmarkRuns) {
        runRepository.deleteAll(benchmarkRuns);
    }
}
