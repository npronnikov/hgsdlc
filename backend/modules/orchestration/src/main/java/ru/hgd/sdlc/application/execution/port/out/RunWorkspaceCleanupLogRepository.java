package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity.WithOwner;

import java.time.Instant;
import java.util.List;

public interface RunWorkspaceCleanupLogRepository {
    List<RunWorkspaceCleanupLogEntity> saveAll(List<RunWorkspaceCleanupLogEntity> entries);

    List<RunWorkspaceCleanupLogEntity> findTop100ByOrderByCleanedAtDescIdDesc();

    List<WithOwner> findRecentWithOwners(String workerId);

    void deleteByCleanedAtBefore(Instant cleanedAt);

}
