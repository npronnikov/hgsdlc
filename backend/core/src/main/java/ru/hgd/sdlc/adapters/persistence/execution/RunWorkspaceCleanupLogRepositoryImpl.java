package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity.WithOwner;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Transactional
public class RunWorkspaceCleanupLogRepositoryImpl implements RunWorkspaceCleanupLogRepository {
    private final RunWorkspaceCleanupLogJpaRepository repository;
    private final NamedParameterJdbcTemplate jdbc;

    public RunWorkspaceCleanupLogRepositoryImpl(RunWorkspaceCleanupLogJpaRepository repository,
            NamedParameterJdbcTemplate jdbc) {
        this.repository = repository;
        this.jdbc = jdbc;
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
    @Transactional(readOnly = true)
    public List<WithOwner> findRecentWithOwners(String workerId) {
        var parameters = new MapSqlParameterSource("legacyOwner", WorkerRegistryRepository.LEGACY_HISTORY_OWNER);
        var filter = "";
        if (workerId != null) {
            filter = "WHERE r.worker_id = :workerId AND r.worker_id <> :legacyOwner";
            parameters.addValue("workerId", workerId);
        }
        return jdbc.query("""
                SELECT l.id, l.run_id, l.run_status, l.cleaned_at, l.size_bytes, l.reason, l.triggered_by,
                    NULLIF(r.worker_id, :legacyOwner) AS worker_id
                FROM run_workspace_cleanup_log l
                LEFT JOIN runs r ON r.id = l.run_id
                %s
                ORDER BY l.cleaned_at DESC, l.id DESC LIMIT 100
                """.formatted(filter), parameters, (row, index) -> new WithOwner(
                        RunWorkspaceCleanupLogEntity.builder().id(row.getObject("id", UUID.class))
                                .runId(row.getObject("run_id", UUID.class))
                                .runStatus(RunStatus.valueOf(row.getString("run_status")))
                                .cleanedAt(row.getObject("cleaned_at", OffsetDateTime.class).toInstant())
                                .sizeBytes(row.getLong("size_bytes"))
                                .reason(WorkspaceCleanupReason.valueOf(row.getString("reason")))
                                .triggeredBy(row.getString("triggered_by")).build(),
                        row.getString("worker_id")));
    }

    @Override
    public void deleteByCleanedAtBefore(Instant cleanedAt) {
        repository.deleteExpiredForClearedRuns(cleanedAt);
    }
}
