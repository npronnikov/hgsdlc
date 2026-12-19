package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Repository;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Persistent basket whose cases are completed production Runs verified by their owners. */
@Service
@RequiredArgsConstructor
public class BenchmarkBasketService {
    private final JdbcTemplate jdbc;
    private final BenchmarkSourceRuns runs;
    private final ObjectMapper json;
    private final BenchmarkCaseOwnership ownership;

    private BenchmarkSourceReader sourceReader;
    private BenchmarkLocalSourceReader localSourceReader;
    private BenchmarkSourceAccess sourceAccess;
    private TransactionTemplate caseWrites;
    private OperationGateway operations;
    private ProjectTransactionQueries projects;

    @Autowired
    void configureCaseWrites(PlatformTransactionManager transactions) {
        caseWrites = new TransactionTemplate(transactions);
    }

    @Autowired(required = false)
    void setSourceReader(BenchmarkSourceReader sourceReader) {
        this.sourceReader = sourceReader;
    }

    @Autowired(required = false)
    void setLocalSourceReader(BenchmarkLocalSourceReader localSourceReader) {
        this.localSourceReader = localSourceReader;
    }

    @Autowired
    void configureAuthorization(BenchmarkSourceAccess sourceAccess) {
        this.sourceAccess = sourceAccess;
    }

    @Autowired
    void configureCommands(OperationGateway operations, ProjectTransactionQueries projects) {
        this.operations = operations;
        this.projects = projects;
    }

    public record SourceOption(UUID runId, String featureRequest, Instant finishedAt, String flow,
                               List<String> aliases, boolean protectedRun) {}
    public record Basket(UUID id, UUID projectId, String referenceFlow, List<String> aliases,
                         long resourceVersion, List<BasketCase> cases) {}
    public record BasketCase(UUID id, UUID sourceRunId, String featureRequest, String healthStatus,
                             String healthReason, Instant checkedAt) {}
    private record CopyCase(UUID sourceRunId, UUID sourceRunUuid, String sourceSnapshotHash,
                            String sourceManifestJson, String featureRequest, Timestamp checkedAt,
                            String healthStatus, String healthReason) {}

    public List<SourceOption> eligibleSources(UUID projectId, String flow, List<String> aliases) {
        List<String> normalized = normalizeAliases(aliases);
        if (flow == null || flow.isBlank()) throw new ValidationException("reference_flow is required");
        return runs.listForProject(projectId).stream()
                .filter(run -> isEligible(run, projectId, flow, normalized))
                .map(run -> new SourceOption(run.id(), run.featureRequest(), run.finishedAt(),
                        run.flowCanonicalName(), normalized, run.benchmarkProtected()))
                .toList();
    }

    @Transactional
    public UUID create(UUID projectId, String referenceFlow, List<String> aliases, String actor) {
        if (projectId == null || referenceFlow == null || referenceFlow.isBlank()) {
            throw new ValidationException("project_id and reference_flow are required");
        }
        List<String> normalized = normalizeAliases(aliases);
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO benchmark_baskets(id, project_id, reference_flow, repository_aliases_json, created_by, created_at, updated_at, resource_version) VALUES(?,?,?,?,?,?,?,0)",
                id, projectId, referenceFlow, encode(normalized), actor, Timestamp.from(now), Timestamp.from(now));
        return id;
    }

    public Basket get(UUID basketId) {
        List<Basket> rows = jdbc.query("SELECT id, project_id, reference_flow, repository_aliases_json, resource_version FROM benchmark_baskets WHERE id=?",
                (rs, row) -> new Basket(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                        rs.getString("reference_flow"), decodeAliases(rs.getString("repository_aliases_json")),
                        rs.getLong("resource_version"), List.of()), basketId);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark basket not found: " + basketId);
        Basket basket = rows.getFirst();
        List<BasketCase> cases = jdbc.query("SELECT id, source_run_uuid, feature_request, health_status, health_reason, checked_at FROM benchmark_basket_cases WHERE basket_id=? ORDER BY created_at, id",
                (rs, row) -> new BasketCase(rs.getObject("id", UUID.class), rs.getObject("source_run_uuid", UUID.class),
                        rs.getString("feature_request"), rs.getString("health_status"),
                        rs.getString("health_reason"), rs.getTimestamp("checked_at").toInstant()), basketId);
        return new Basket(basket.id(), basket.projectId(), basket.referenceFlow(), basket.aliases(), basket.resourceVersion(), cases);
    }

    private record PreparedSource(long basketVersion, long runVersion, Identity owner, BenchmarkSourceHealth health) {}

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Basket addCase(UUID basketId, UUID sourceRunId, User actor, String callerCredential) {
        var basket = get(basketId);
        requireUnassigned(basketId);
        var run = runs.find(sourceRunId)
                .orElseThrow(() -> new NotFoundException("Source Run not found: " + sourceRunId));
        requireEligible(run, basket);
        var owner = ownership.sourceOwner(sourceRunId);
        var health = requireHealthy(checkSource(run, basket.aliases(), owner, callerCredential));
        var prepared = new PreparedSource(basket.resourceVersion(), run.resourceVersion(), owner, health);
        return caseWrites.execute(status -> addCaseLocked(basketId, sourceRunId, actor, prepared));
    }

    private Basket addCaseLocked(UUID basketId, UUID sourceRunId, User actor, PreparedSource prepared) {
        ownership.lockOwners(Set.of(prepared.owner()));
        lockBasket(basketId);
        requireUnassigned(basketId);
        Basket basket = get(basketId);
        Source run = runs.findForUpdate(sourceRunId)
                .orElseThrow(() -> new NotFoundException("Source Run not found: " + sourceRunId));
        requireEligible(run, basket);
        requireCurrentProjectAccess(basket.projectId(), actor.getId());
        ownership.requireRunOwner(sourceRunId, prepared.owner());
        if (prepared.basketVersion() != basket.resourceVersion() || prepared.runVersion() != run.resourceVersion()) {
            throw new ConflictException("Benchmark basket or source changed before adding the case");
        }
        String manifest = encode(prepared.health().manifest());
        Instant now = Instant.now();
        jdbc.update("INSERT INTO benchmark_basket_cases(id, basket_id, source_run_id, source_run_uuid, source_snapshot_hash, source_manifest_json, feature_request, checked_at, health_status, created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), basketId, run.id(), run.id(), sha256(run.flowSnapshotJson().getBytes(StandardCharsets.UTF_8)),
                manifest, run.featureRequest(), Timestamp.from(now), "HEALTHY", Timestamp.from(now));
        if (!run.benchmarkProtected()) {
            runs.protect(run.id());
        }
        jdbc.update("UPDATE benchmark_baskets SET updated_at=?, resource_version=resource_version+1 WHERE id=?", Timestamp.from(now), basketId);
        return get(basketId);
    }

    private void requireEligible(Source run, Basket basket) {
        if (!isEligible(run, basket.projectId(), basket.referenceFlow(), basket.aliases())) {
            throw new ValidationException("Source Run is outside basket scope or is not a completed production Run");
        }
    }

    private BenchmarkSourceHealth requireHealthy(BenchmarkSourceHealth health) {
        if (!"HEALTHY".equals(health.status())) {
            throw new ValidationException(health.reason());
        }
        return health;
    }

    @Transactional
    public Basket removeCase(UUID basketId, UUID caseId) {
        lockBasket(basketId);
        requireUnassigned(basketId);
        int removed = jdbc.update("DELETE FROM benchmark_basket_cases WHERE basket_id=? AND id=?", basketId, caseId);
        if (removed == 0) throw new NotFoundException("Benchmark basket case not found: " + caseId);
        jdbc.update("UPDATE benchmark_baskets SET updated_at=?, resource_version=resource_version+1 WHERE id=?", Timestamp.from(Instant.now()), basketId);
        return get(basketId);
    }

    public BenchmarkSourceHealth health(UUID sourceRunId, List<String> aliases) {
        return health(sourceRunId, aliases, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public BenchmarkSourceHealth health(UUID sourceRunId, List<String> aliases, String callerCredential) {
        Source run = runs.find(sourceRunId).orElse(null);
        if (run == null) return new BenchmarkSourceHealth(Instant.now(), "UNAVAILABLE", "Source Run was explicitly purged", Map.of());
        List<String> normalized = normalizeAliases(aliases);
        return checkSource(run, normalized, ownership.sourceOwner(sourceRunId), callerCredential);
    }

    BenchmarkSourceHealth checkSource(Source run, List<String> aliases, Identity owner, String callerCredential) {
        return sourceReader == null ? inspect(run, aliases, owner)
                : sourceReader.inspectSource(run.id(), owner, run.resourceVersion(), aliases, callerCredential);
    }

    void requireCurrentProjectAccess(UUID projectId, UUID actorId) {
        sourceAccess.requireCurrentProjectAccess(projectId, actorId);
    }

    void requireCurrentBasketAccess(UUID basketId, UUID actorId) {
        requireCurrentProjectAccess(projectId(basketId), actorId);
    }

    UUID projectId(UUID basketId) {
        return jdbc.query("SELECT project_id FROM benchmark_baskets WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), basketId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Benchmark basket not found: " + basketId));
    }

    public String manifestChangeReason(String savedManifestJson, BenchmarkSourceHealth health) {
        return BenchmarkSourceAccess.manifestChangeReason(json, savedManifestJson, health);
    }

    public void lockBasket(UUID basketId) {
        List<UUID> rows = jdbc.query("SELECT id FROM benchmark_baskets WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), basketId);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark basket not found: " + basketId);
    }

    // Both launch and purge lock the project first. Inserting a copy or definition
    // also acquires FK locks on that project and may touch the source Runs.
    void lockMutationScope(UUID basketId) {
        UUID projectId = projectId(basketId);
        projects.lockById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
        lockBasket(basketId);
    }

    @Transactional
    public Basket copy(UUID basketId, String actor) {
        lockMutationScope(basketId);
        return copyLocked(basketId, actor);
    }

    public Basket copy(UUID basketId, User actor, OperationGateway.Request<Basket> receipt) {
        return operations.command(receipt, () -> requireCurrentBasketAccess(basketId, actor.getId()),
                () -> {
                    lockMutationScope(basketId);
                    return basketId;
                },
                locked -> new OperationGateway.Response<>(201, copyLocked(locked, actor.getUsername()))).body();
    }

    private Basket copyLocked(UUID basketId, String actor) {
        Basket original = get(basketId);
        UUID copyId = create(original.projectId(), original.referenceFlow(), original.aliases(), actor);
        Instant now = Instant.now();
        List<CopyCase> cases = jdbc.query("""
                SELECT source_run_id, source_run_uuid, source_snapshot_hash, source_manifest_json,
                       feature_request, checked_at, health_status, health_reason
                FROM benchmark_basket_cases WHERE basket_id=? ORDER BY created_at, id
                """, (rs, index) -> new CopyCase(rs.getObject("source_run_id", UUID.class),
                rs.getObject("source_run_uuid", UUID.class), rs.getString("source_snapshot_hash"),
                rs.getString("source_manifest_json"), rs.getString("feature_request"),
                rs.getTimestamp("checked_at"), rs.getString("health_status"),
                rs.getString("health_reason")), basketId);
        int ordinal = 0;
        for (CopyCase item : cases) {
            ordinal++;
            jdbc.update("""
                    INSERT INTO benchmark_basket_cases(id, basket_id, source_run_id, source_run_uuid,
                        source_snapshot_hash, source_manifest_json, feature_request, checked_at,
                        health_status, health_reason, created_at) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, UUID.randomUUID(), copyId, item.sourceRunId(), item.sourceRunUuid(),
                    item.sourceSnapshotHash(), item.sourceManifestJson(), item.featureRequest(),
                    item.checkedAt(), item.healthStatus(), item.healthReason(),
                    Timestamp.from(now.plusMillis(ordinal)));
        }
        return get(copyId);
    }

    private void requireUnassigned(UUID basketId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM benchmarks WHERE basket_id=?",
                Integer.class, basketId);
        if (count != null && count > 0) {
            throw new ConflictException("Saved benchmark basket cannot be changed directly");
        }
    }

    private boolean isEligible(Source run, UUID projectId, String flow, List<String> aliases) {
        if (!run.projectId().equals(projectId) || !flow.equals(run.flowCanonicalName())
                || run.status() != RunStatus.COMPLETED
                || !BenchmarkSourceAccess.isProductionSource(run) || run.clearedAt() != null) return false;
        List<String> actual = runs.repositories(run.id()).stream()
                .map(Repository::alias).sorted().toList();
        return actual.equals(aliases);
    }

    BenchmarkSourceHealth inspect(Source run, List<String> aliases, Identity owner) {
        if (localSourceReader == null) {
            throw new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
        }
        return localSourceReader.inspect(run, aliases, owner);
    }

    static List<String> normalizeAliases(List<String> aliases) {
        return BenchmarkSourceAccess.normalizeAliases(aliases);
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    private List<String> decodeAliases(String value) {
        try { return json.readValue(value, json.getTypeFactory().constructCollectionType(List.class, String.class)); }
        catch (JsonProcessingException ex) { throw new IllegalStateException(ex); }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static String sha256(byte[] data) { return hex(digest().digest(data)); }
    private static String hex(byte[] data) { return java.util.HexFormat.of().formatHex(data); }
}
