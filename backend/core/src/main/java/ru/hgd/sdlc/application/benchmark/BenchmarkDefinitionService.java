package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BenchmarkDefinitionService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final BenchmarkBasketService baskets;
    private final BenchmarkRunService runs;

    private TransactionTemplate launches;

    @Autowired
    void configureLaunchTransaction(PlatformTransactionManager transactions) {
        launches = new TransactionTemplate(transactions);
    }

    public record View(UUID id, UUID projectId, BenchmarkBasketService.Basket basket,
                       BenchmarkRunService.DraftRequest config, long resourceVersion,
                       Instant createdAt, Instant updatedAt, List<BenchmarkRunService.RunView> runs,
                       List<String> envKeys, Map<UUID, RunVerdict> runVerdicts) {}

    public record RunVerdict(String systemRecommendation, String userDecision) {}

    public record RegistryRow(UUID id, UUID projectId, Instant updatedAt,
                              String referenceFlow, String challengerFlow, String gateMode,
                              long basketCaseCount, long runCount, long completedRunCount,
                              long runCaseCount, long assistanceRequiredRunCount,
                              Instant latestHealthCheck, String lastRunStatus, boolean hasRunningRun) {}

    private record Row(UUID id, UUID projectId, UUID basketId, String configJson,
                       long resourceVersion, Instant createdAt, Instant updatedAt) {}

    @Transactional
    public View create(BenchmarkRunService.DraftRequest config, String actor) {
        runs.validateDraft(config);
        var basket = baskets.get(config.basketId());
        requireUnassignedBasket(basket.id(), null);
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO benchmarks(id, project_id, basket_id, config_json, created_by, created_at,
                                       updated_at, resource_version) VALUES(?,?,?,?,?,?,?,0)
                """, id, basket.projectId(), basket.id(), encode(config), actor,
                Timestamp.from(now), Timestamp.from(now));
        return get(id);
    }

    @Transactional
    public View update(UUID id, BenchmarkRunService.DraftRequest config, long expectedVersion) {
        if (config == null) throw new ValidationException("Benchmark configuration is required");
        Row current = row(id, true);
        if (current.resourceVersion() != expectedVersion) {
            throw new ConflictException("Benchmark configuration changed before update");
        }
        BenchmarkRunService.DraftRequest effective = withEnv(decode(current.configJson()), config);
        runs.validateDraft(effective);
        var basket = baskets.get(config.basketId());
        if (!current.projectId().equals(basket.projectId())) {
            throw new ValidationException("Basket must belong to this project");
        }
        requireUnassignedBasket(basket.id(), id);
        int updated = jdbc.update("""
                UPDATE benchmarks SET basket_id=?, config_json=?, updated_at=?,
                                      resource_version=resource_version+1
                WHERE id=? AND resource_version=?
                """, basket.id(), encode(effective), Timestamp.from(Instant.now()), id, expectedVersion);
        if (updated != 1) throw new ConflictException("Benchmark configuration changed before update");
        return get(id);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public BenchmarkRunService.RunView launch(UUID id, long expectedVersion,
                                               long expectedBasketVersion, String actor) {
        return launch(id, expectedVersion, expectedBasketVersion, actor, null, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public BenchmarkRunService.RunView launch(UUID id, long expectedVersion, long expectedBasketVersion,
            User actor, String callerCredential) {
        return launch(id, expectedVersion, expectedBasketVersion, actor.getUsername(), actor.getId(), callerCredential);
    }

    private BenchmarkRunService.RunView launch(UUID id, long expectedVersion, long expectedBasketVersion,
            String actor, UUID actorId, String callerCredential) {
        Row snapshot = row(id, false);
        if (snapshot.resourceVersion() != expectedVersion) {
            throw new ConflictException("Benchmark configuration changed before launch");
        }
        runs.requireActiveLaunchProject(snapshot.projectId());
        var prepared = runs.usesOwnedCases() ? runs.prepareOwnedCases(snapshot.basketId(), expectedBasketVersion,
                decode(snapshot.configJson()), callerCredential) : null;
        return launches.execute(status -> launchLocked(snapshot, expectedBasketVersion, actor, actorId, prepared));
    }

    private BenchmarkRunService.RunView launchLocked(Row snapshot, long expectedBasketVersion,
            String actor, UUID actorId, BenchmarkRunService.PreparedCases prepared) {
        runs.lockActiveLaunchProject(snapshot.projectId());
        if (prepared != null) {
            runs.lockPreparedOwners(prepared);
        }
        Row current = row(snapshot.id(), true);
        if (current.resourceVersion() != snapshot.resourceVersion()) {
            throw new ConflictException("Benchmark configuration changed before launch");
        }
        baskets.lockBasket(current.basketId());
        var basket = baskets.get(current.basketId());
        if (basket.resourceVersion() != expectedBasketVersion) {
            throw new ConflictException("Benchmark basket changed before launch");
        }
        if (prepared != null && actorId != null) {
            baskets.requireCurrentProjectAccess(basket.projectId(), actorId);
        }
        return runs.launchWithLockedProject(current.id(), current.resourceVersion(), decode(current.configJson()),
                actor, prepared);
    }

    public View get(UUID id) {
        Row row = row(id, false);
        BenchmarkRunService.DraftRequest config = decode(row.configJson());
        var benchmarkRuns = runs.listForBenchmark(id);
        return new View(row.id(), row.projectId(), baskets.get(row.basketId()),
                withoutEnv(config), row.resourceVersion(), row.createdAt(), row.updatedAt(),
                benchmarkRuns, config.env() == null ? List.of() : List.copyOf(config.env().keySet()),
                benchmarkRuns.isEmpty() ? Map.of() : verdictsForBenchmark(id));
    }

    Map<UUID, RunVerdict> verdictsForBenchmark(UUID benchmarkId) {
        Map<UUID, RunVerdict> verdicts = new LinkedHashMap<>();
        jdbc.query("""
                SELECT b.id, b.reference_flow, b.challenger_flow, r.id AS recommendation_id,
                       r.recommended_flow, d.decision, dr.recommended_flow AS decided_flow
                FROM benchmark_runs b
                LEFT JOIN benchmark_comparison_snapshots s ON s.id=(
                    SELECT id FROM benchmark_comparison_snapshots
                    WHERE benchmark_run_id=b.id ORDER BY version_no DESC LIMIT 1)
                LEFT JOIN benchmark_recommendations r ON r.comparison_snapshot_id=s.id
                LEFT JOIN benchmark_user_decisions d ON d.id=(
                    SELECT ud.id FROM benchmark_user_decisions ud
                    JOIN benchmark_recommendations ur ON ur.id=ud.recommendation_id
                    WHERE ur.benchmark_run_id=b.id ORDER BY ud.decided_at DESC, ud.id DESC LIMIT 1)
                LEFT JOIN benchmark_recommendations dr ON dr.id=d.recommendation_id
                WHERE b.benchmark_id=?
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
            String reference = rs.getString("reference_flow");
            String challenger = rs.getString("challenger_flow");
            String recommendedFlow = rs.getString("recommended_flow");
            String system = rs.getObject("recommendation_id") == null ? null
                    : recommendedFlow == null ? "INCONCLUSIVE"
                    : recommendedFlow.equals(challenger) ? "RECOMMEND" : "NOT_RECOMMEND";
            String decision = rs.getString("decision");
            String decidedFlow = rs.getString("decided_flow");
            if ("ACCEPT".equals(decision) || "REJECT".equals(decision)) {
                decision = decidedFlow == null ? "DEFER"
                        : decidedFlow.equals("ACCEPT".equals(decision) ? challenger : reference)
                        ? "RECOMMEND" : "NOT_RECOMMEND";
            }
            verdicts.put(rs.getObject("id", UUID.class), new RunVerdict(system, decision));
        }, benchmarkId);
        return verdicts;
    }

    public List<View> list(UUID projectId) {
        List<UUID> ids = jdbc.query("SELECT id FROM benchmarks WHERE project_id=? ORDER BY updated_at DESC",
                (rs, index) -> rs.getObject(1, UUID.class), projectId);
        return ids.stream().map(this::get).toList();
    }

    @Transactional(readOnly = true)
    public List<RegistryRow> registry(Collection<UUID> projectIds) {
        if (projectIds.isEmpty()) return List.of();
        return new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT b.id, b.project_id, b.updated_at, b.config_json, basket.reference_flow,
                       (SELECT COUNT(*) FROM benchmark_basket_cases bc WHERE bc.basket_id = b.basket_id) AS basket_case_count,
                       COALESCE(rc.run_count, 0) AS run_count,
                       COALESCE(rc.completed_count, 0) AS completed_count,
                       COALESCE(rc.case_count, 0) AS run_case_count,
                       COALESCE(rc.assistance_required_count, 0) AS assistance_required_count,
                       rc.latest_health_check, rc.last_run_status, COALESCE(rc.has_running_run, 0) AS has_running_run
                FROM benchmarks b JOIN benchmark_baskets basket ON basket.id = b.basket_id
                LEFT JOIN (
                    SELECT r.benchmark_id, COUNT(*) AS run_count,
                           SUM(CASE WHEN r.status = 'COMPLETED' THEN 1 ELSE 0 END) AS completed_count,
                           MAX(CASE WHEN r.status = 'RUNNING' THEN 1 ELSE 0 END) AS has_running_run,
                           MAX(CASE WHEN r.latest_rank = 1 THEN r.status ELSE NULL END) AS last_run_status,
                           SUM(r.case_count) AS case_count,
                           SUM(r.assistance_required) AS assistance_required_count,
                           MAX(r.latest_health_check) AS latest_health_check
                    FROM (
                        SELECT r.benchmark_id, r.status, COUNT(c.benchmark_run_id) AS case_count,
                               MAX(CASE WHEN c.status = 'ASSISTANCE_REQUIRED' THEN 1 ELSE 0 END) AS assistance_required,
                               MAX(c.health_checked_at) AS latest_health_check,
                               ROW_NUMBER() OVER (PARTITION BY r.benchmark_id ORDER BY r.created_at DESC, r.id DESC) AS latest_rank
                        FROM benchmark_runs r
                        JOIN benchmarks definition ON definition.id = r.benchmark_id
                        LEFT JOIN benchmark_run_cases c ON c.benchmark_run_id = r.id
                        WHERE definition.project_id IN (:projectIds)
                        GROUP BY r.benchmark_id, r.id, r.status, r.created_at
                    ) r
                    GROUP BY r.benchmark_id
                ) rc ON rc.benchmark_id = b.id
                WHERE b.project_id IN (:projectIds)
                ORDER BY b.updated_at DESC, b.id DESC
                """, Map.of("projectIds", projectIds), (rs, row) -> {
            var config = decode(rs.getString("config_json"));
            Timestamp health = rs.getTimestamp("latest_health_check");
            return new RegistryRow(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                    rs.getTimestamp("updated_at").toInstant(), rs.getString("reference_flow"),
                    config.challengerFlow(), config.gateMode(), rs.getLong("basket_case_count"),
                    rs.getLong("run_count"), rs.getLong("completed_count"), rs.getLong("run_case_count"),
                    rs.getLong("assistance_required_count"), health == null ? null : health.toInstant(),
                    rs.getString("last_run_status"), rs.getInt("has_running_run") != 0);
        });
    }

    private Row row(UUID id, boolean forUpdate) {
        String sql = "SELECT id, project_id, basket_id, config_json, resource_version, created_at, updated_at "
                + "FROM benchmarks WHERE id=?" + (forUpdate ? " FOR UPDATE" : "");
        List<Row> rows = jdbc.query(sql, (rs, index) -> new Row(rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getObject("basket_id", UUID.class),
                rs.getString("config_json"), rs.getLong("resource_version"),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()), id);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark not found: " + id);
        return rows.getFirst();
    }

    private void requireUnassignedBasket(UUID basketId, UUID currentId) {
        List<UUID> owners = jdbc.query("SELECT id FROM benchmarks WHERE basket_id=?",
                (rs, index) -> rs.getObject(1, UUID.class), basketId);
        if (!owners.isEmpty() && !owners.getFirst().equals(currentId)) {
            throw new ConflictException("Basket belongs to another benchmark");
        }
    }

    private String encode(BenchmarkRunService.DraftRequest config) {
        try { return json.writeValueAsString(config); }
        catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    private BenchmarkRunService.DraftRequest decode(String config) {
        try { return json.readValue(config, BenchmarkRunService.DraftRequest.class); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Invalid benchmark configuration", ex); }
    }

    private BenchmarkRunService.DraftRequest withoutEnv(BenchmarkRunService.DraftRequest config) {
        return new BenchmarkRunService.DraftRequest(config.basketId(), config.challengerFlow(),
                config.gateMode(), config.judgeName(), config.judgeModel(), config.language(),
                config.additionalInstruction(), config.skills(), config.subagents(),
                config.additionalSchemaJson(), Map.of(), config.externalGateBindings(), config.runModel());
    }

    private BenchmarkRunService.DraftRequest withEnv(BenchmarkRunService.DraftRequest stored,
                                                     BenchmarkRunService.DraftRequest update) {
        Map<String, String> env = new LinkedHashMap<>();
        if (Objects.equals(stored.challengerFlow(), update.challengerFlow()) && stored.env() != null) {
            env.putAll(stored.env());
        }
        if (update.env() != null) update.env().forEach((key, value) -> {
            if (key == null || key.isBlank()) return;
            if (value == null || value.isBlank()) env.remove(key.trim());
            else env.put(key.trim(), value.trim());
        });
        return new BenchmarkRunService.DraftRequest(update.basketId(), update.challengerFlow(),
                update.gateMode(), update.judgeName(), update.judgeModel(), update.language(),
                update.additionalInstruction(), update.skills(), update.subagents(),
                update.additionalSchemaJson(), env, update.externalGateBindings(), update.runModel());
    }
}
