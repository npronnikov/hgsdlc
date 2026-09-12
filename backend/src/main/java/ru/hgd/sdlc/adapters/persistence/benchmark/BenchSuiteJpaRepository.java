package ru.hgd.sdlc.adapters.persistence.benchmark;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteEntity;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BenchSuiteJpaRepository extends JpaRepository<BenchSuiteEntity, UUID> {
    List<BenchSuiteEntity> findAllByOrderByCreatedAtDesc();

    List<BenchSuiteEntity> findByStatusOrderByCreatedAtDesc(BenchSuiteStatus status);

    List<BenchSuiteEntity> findByProjectIdOrderByCreatedAtDesc(UUID projectId);

    List<BenchSuiteEntity> findByStatusAndProjectIdOrderByCreatedAtDesc(BenchSuiteStatus status, UUID projectId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<BenchSuiteEntity> findWithLockingById(UUID id);
}
