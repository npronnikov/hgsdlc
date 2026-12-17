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
    public List<RunRepositoryEntity> findByRunIdInOrderByRunIdAscSelectionOrderAscAliasAsc(Collection<UUID> runIds) {
        if (runIds == null || runIds.isEmpty()) {
            return List.of();
        }
        return repository.findByRunIdInOrderByRunIdAscSelectionOrderAscAliasAsc(runIds);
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

    @Override
    @Transactional(readOnly = true)
    public Optional<PushIntent> findPushIntent(UUID runId, String alias) {
        return repository.findPushIntent(runId, alias).map(row -> new PushIntent(row.getCommitSha(),
                row.getExpectedRemoteSha(), RunPublishStatus.valueOf(row.getStatus()), row.getRepositoryVersion()));
    }

    @Override
    public boolean reservePush(UUID runId, String alias, String commitSha, String expectedRemoteSha, long repositoryVersion) {
        return repository.reservePush(runId, alias, commitSha, expectedRemoteSha, repositoryVersion, Instant.now()) == 1;
    }

    @Override
    public boolean finishPush(UUID runId, String alias, PushIntent intent, RunPublishStatus outcome) {
        return repository.finishPush(runId, alias, intent.commitSha(), intent.expectedRemoteSha(), intent.status().name(),
                intent.repositoryVersion(), outcome.name(), Instant.now()) == 1;
    }
}
