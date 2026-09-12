package ru.hgd.sdlc.adapters.persistence.benchmark;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.benchmark.BenchSuiteTaskAttachmentEntity;

import java.util.List;
import java.util.UUID;

public interface BenchSuiteTaskAttachmentJpaRepository extends JpaRepository<BenchSuiteTaskAttachmentEntity, UUID> {
    List<BenchSuiteTaskAttachmentEntity> findBySuiteIdAndTaskIdOrderByFileNameAsc(UUID suiteId, UUID taskId);
}
