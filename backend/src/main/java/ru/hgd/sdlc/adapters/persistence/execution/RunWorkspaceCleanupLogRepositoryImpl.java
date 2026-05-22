package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;

import java.time.Instant;
import java.util.List;

@Transactional
public class RunWorkspaceCleanupLogRepositoryImpl implements RunWorkspaceCleanupLogRepository {
    private final RunWorkspaceCleanupLogJpaRepository repository;

    public RunWorkspaceCleanupLogRepositoryImpl(RunWorkspaceCleanupLogJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<RunWorkspaceCleanupLogEntity> saveAll(List<RunWorkspaceCleanupLogEntity> entries) {
        return repository.saveAll(entries);
    }

    @Override
    public List<RunWorkspaceCleanupLogEntity> findTop100ByOrderByCleanedAtDescIdDesc() {
        return repository.findTop100ByOrderByCleanedAtDescIdDesc();
    }

    @Override
    public void deleteByCleanedAtBefore(Instant cleanedAt) {
        repository.deleteExpiredForClearedRuns(cleanedAt);
    }
}
