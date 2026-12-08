package ru.hgd.sdlc.adapters.persistence.execution;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
public class RunWorkerQueueRepositoryImpl implements RunWorkerQueueRepository {
    private static final String READY = """
            cleared_at IS NULL
            AND (status IN ('CREATED', 'QUEUED')
                OR (status = 'WAITING_PUBLISH' AND publish_status = 'PENDING'))
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public RunWorkerQueueRepositoryImpl(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<String> findOwner(UUID runId) {
        return jdbc.queryForList("SELECT worker_id FROM runs WHERE id = :id", Map.of("id", runId), String.class)
                .stream().findFirst();
    }

    @Override
    public Optional<DispatchableRun> findDispatchable(Identity owner, UUID runId) {
        return jdbc.query("""
                SELECT r.resource_version, r.current_node_id, r.status, attempt.id AS attempt_id
                FROM runs r
                JOIN run_workers w ON w.worker_id = r.worker_id
                LEFT JOIN LATERAL (
                    SELECT e.id FROM node_executions e
                    WHERE e.run_id = r.id AND e.node_id = r.current_node_id
                    ORDER BY e.attempt_no DESC, e.id DESC
                    LIMIT 1
                ) attempt ON true
                WHERE r.id = :runId AND r.worker_id = :workerId AND w.incarnation_id = :incarnationId
                    AND w.state IN ('READY', 'DRAINING')
                    AND (r.status = 'STOPPING' OR (%s))
                """.formatted(READY),
                Map.of("runId", runId, "workerId", owner.workerId(), "incarnationId", owner.incarnationId()),
                (row, index) -> new DispatchableRun(
                        new RunWork(runId, owner.workerId(), owner.incarnationId(), row.getLong("resource_version"),
                                row.getString("current_node_id"), row.getObject("attempt_id", UUID.class)),
                        DispatchableRun.Stage.valueOf(row.getString("status")))).stream().findFirst();
    }

    @Override
    public List<DueRun> findDueOwned(String workerId, DueRun after, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("Run queue page size must be positive");
        }
        var parameters = new MapSqlParameterSource("workerId", workerId).addValue("limit", limit);
        String cursorFilter = "";
        if (after != null) {
            cursorFilter = "WHERE (priority, created_at, id) > (:afterPriority, :afterCreatedAt, :afterId)";
            parameters.addValue("afterPriority", after.priority())
                    .addValue("afterCreatedAt", after.createdAt().atOffset(ZoneOffset.UTC))
                    .addValue("afterId", after.runId());
        }
        return jdbc.query("""
                WITH due AS (
                    SELECT id, created_at, CASE
                        WHEN status = 'STOPPING' THEN 0
                        WHEN launch_source = 'BENCHMARK' THEN 2
                        ELSE 1
                    END AS priority
                    FROM runs
                    WHERE worker_id = :workerId AND (status = 'STOPPING' OR (%s))
                )
                SELECT id, created_at, priority FROM due
                %s
                ORDER BY priority, created_at, id
                LIMIT :limit
                """.formatted(READY, cursorFilter), parameters, (row, index) -> new DueRun(
                row.getObject("id", UUID.class), row.getObject("created_at", OffsetDateTime.class).toInstant(),
                row.getInt("priority")));
    }

    @Override
    public Map<String, Long> countReadyByWorker(Collection<String> workerIds) {
        if (workerIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.query("""
                SELECT worker_id, count(*) AS ready_count
                FROM runs
                WHERE worker_id IN (:workerIds) AND %s
                GROUP BY worker_id
                """.formatted(READY), Map.of("workerIds", workerIds),
                (row, index) -> Map.entry(row.getString("worker_id"), row.getLong("ready_count")))
                .stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}
