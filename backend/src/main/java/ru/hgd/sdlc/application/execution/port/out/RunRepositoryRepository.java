package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RunRepositoryRepository {
    List<RunRepositoryEntity> findByRunIdOrderBySelectionOrderAscAliasAsc(UUID runId);

    Optional<RunRepositoryEntity> findByRunIdAndAlias(UUID runId, String alias);

    List<RunRepositoryEntity> saveAll(List<RunRepositoryEntity> repositories);

    void recordBaseHeadSha(UUID runId, String alias, String baseHeadSha);

    void updatePublishState(
            UUID runId,
            String alias,
            RunPublishStatus publishStatus,
            RunPublishStatus pushStatus,
            RunPublishStatus prStatus,
            String commitSha,
            String prUrl,
            Integer prNumber
    );

    void deleteByRunIdIn(Collection<UUID> runIds);
}
