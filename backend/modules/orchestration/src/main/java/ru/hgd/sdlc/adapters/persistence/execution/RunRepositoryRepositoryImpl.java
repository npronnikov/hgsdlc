package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.event.RunChangeKind;
import ru.hgd.sdlc.application.execution.event.RunReadSection;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;

@Transactional
public class RunRepositoryRepositoryImpl implements RunRepositoryRepository {
    private final RunRepositoryJpaRepository repository;
    private final RunChangeRecorder changes;

    public RunRepositoryRepositoryImpl(RunRepositoryJpaRepository repository, RunChangeRecorder changes) {
        this.repository = repository;
        this.changes = changes;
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
        if (repository.recordBaseHeadShaIfAbsent(runId, alias, baseHeadSha, Instant.now()) == 1) {
            changes.record(runId, RunChangeKind.REPOSITORY_CHANGED);
        }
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
        var previous = repository.lockPrIdentity(runId, alias).orElse(null);
        int updated = repository.updatePublishState(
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
        if (updated == 1) {
            changes.record(runId, RunChangeKind.REPOSITORY_CHANGED);
            if (previous != null) {
                boolean wasSkipped = RunPublishStatus.SKIPPED.name().equals(previous.getPrStatus());
                boolean isSkipped = prStatus == RunPublishStatus.SKIPPED;
                if (wasSkipped != isSkipped || !isSkipped && (!Objects.equals(previous.getPrUrl(), prUrl)
                        || !Objects.equals(previous.getPrNumber(), prNumber))) {
                    changes.record(runId, RunReadSection.PULL_REQUESTS);
                }
            }
        }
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
        boolean reserved = repository.reservePush(runId, alias, commitSha, expectedRemoteSha, repositoryVersion, Instant.now()) == 1;
        if (reserved) {
            changes.record(runId, RunChangeKind.REPOSITORY_CHANGED);
        }
        return reserved;
    }

    @Override
    public boolean finishPush(UUID runId, String alias, PushIntent intent, RunPublishStatus outcome) {
        boolean finished = repository.finishPush(runId, alias, intent.commitSha(), intent.expectedRemoteSha(), intent.status().name(),
                intent.repositoryVersion(), outcome.name(), Instant.now()) == 1;
        if (finished) {
            changes.record(runId, RunChangeKind.REPOSITORY_CHANGED);
        }
        return finished;
    }
}
