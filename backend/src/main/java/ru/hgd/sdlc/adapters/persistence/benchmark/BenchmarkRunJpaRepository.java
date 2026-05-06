package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;

import java.util.List;
import java.util.UUID;

public interface BenchmarkRunJpaRepository extends JpaRepository<BenchmarkRunEntity, UUID> {
    List<BenchmarkRunEntity> findByCaseIdOrderByCreatedAtDesc(UUID caseId);

    List<BenchmarkRunEntity> findAllByOrderByCreatedAtDesc();

    void deleteByCaseId(UUID caseId);
}
