package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.hgd.sdlc.domain.benchmark.BenchmarkRunEntity;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface BenchmarkRunJpaRepository extends JpaRepository<BenchmarkRunEntity, UUID> {
    List<BenchmarkRunEntity> findByCaseIdOrderByCreatedAtDesc(UUID caseId);

    List<BenchmarkRunEntity> findAllByOrderByCreatedAtDesc();

    void deleteByCaseId(UUID caseId);

    @Query("""
            select b
            from BenchmarkRunEntity b
            where b.runAId in :runIds
               or b.runBId in :runIds
               or b.sourceRunId in :runIds
            """)
    List<BenchmarkRunEntity> findReferencedByRunIds(@Param("runIds") Collection<UUID> runIds);
}
