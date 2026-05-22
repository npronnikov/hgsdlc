package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class RunRepositoryRepositoryImpl implements RunRepositoryRepository {
    private final RunRepositoryJpaRepository repository;

    public RunRepositoryRepositoryImpl(RunRepositoryJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<RunRepositoryEntity> findByRunIdOrderBySelectionOrderAscAliasAsc(UUID runId) {
        return repository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);
    }

    @Override
    public Optional<RunRepositoryEntity> findByRunIdAndAlias(UUID runId, String alias) {
        return repository.findByRunIdAndAlias(runId, alias);
    }

    @Override
    public List<RunRepositoryEntity> saveAll(List<RunRepositoryEntity> repositories) {
        if (repositories == null || repositories.isEmpty()) {
            return List.of();
        }
        return repository.saveAll(repositories);
    }

    @Override
    public void recordBaseHeadSha(UUID runId, String alias, String baseHeadSha) {
        repository.recordBaseHeadShaIfAbsent(runId, alias, baseHeadSha, Instant.now());
    }

    @Override
    public void updatePublishState(
            UUID runId,
            String alias,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String commitSha,
            String prUrl,
            Integer prNumber
    ) {
        repository.updatePublishState(
                runId,
                alias,
                publishStatus,
                pushStatus,
                prStatus,
                commitSha,
                prUrl,
                prNumber,
                Instant.now()
        );
    }

    @Override
    public void deleteByRunIdIn(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return;
        }
        repository.deleteByRunIdIn(runIds);
    }
}
