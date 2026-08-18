package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface RunWorkspaceCleanupLogJpaRepository extends JpaRepository<RunWorkspaceCleanupLogEntity, UUID> {
    List<RunWorkspaceCleanupLogEntity> findTop100ByOrderByCleanedAtDescIdDesc();

    void deleteByCleanedAtBefore(Instant cleanedAt);
}
