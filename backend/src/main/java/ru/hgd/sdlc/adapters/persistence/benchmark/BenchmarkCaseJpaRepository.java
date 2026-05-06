package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.benchmark.BenchmarkCaseEntity;

import java.util.List;
import java.util.UUID;

public interface BenchmarkCaseJpaRepository extends JpaRepository<BenchmarkCaseEntity, UUID> {
    List<BenchmarkCaseEntity> findAllByOrderByCreatedAtDesc();
}
