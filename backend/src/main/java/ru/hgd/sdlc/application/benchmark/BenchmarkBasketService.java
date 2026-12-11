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
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Persistent basket whose cases are completed production Runs verified by their owners. */
@Service
@RequiredArgsConstructor
public class BenchmarkBasketService {
    private static final Set<RunLaunchSource> SOURCE_TYPES = Set.of(
            RunLaunchSource.PRODUCT_UI, RunLaunchSource.RUN_CONSOLE,
            RunLaunchSource.SCHEDULE, RunLaunchSource.EXTERNAL_API);

    private final JdbcTemplate jdbc;
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository runRepositories;
    private final RunWorkspacePaths paths;
    private final ObjectMapper json;

    private BenchmarkCaseOwnership ownership;
    private BenchmarkSourceReader sourceReader;
    private AuthorizationService authorization;
    private UserRepository users;
    private TransactionTemplate caseWrites;

    @Autowired
    void configureCaseWrites(PlatformTransactionManager transactions) {
        caseWrites = new TransactionTemplate(transactions);
    }

    @Autowired(required = false)
    void setCaseOwnership(BenchmarkCaseOwnership ownership) {
        this.ownership = ownership;
    }

    @Autowired(required = false)
    void setSourceReader(BenchmarkSourceReader sourceReader) {
        this.sourceReader = sourceReader;
    }

    @Autowired
    void configureAuthorization(AuthorizationService authorization, UserRepository users) {
        this.authorization = authorization;
        this.users = users;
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
        return runs.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                .filter(run -> isEligible(run, projectId, flow, normalized))
                .map(run -> new SourceOption(run.getId(), run.getFeatureRequest(), run.getFinishedAt(),
                        run.getFlowCanonicalName(), normalized, run.isBenchmarkProtected()))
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
        PreparedSource prepared = null;
        if (ownership != null) {
            var basket = get(basketId);
            requireUnassigned(basketId);
            var run = runs.findById(sourceRunId)
                    .orElseThrow(() -> new NotFoundException("Source Run not found: " + sourceRunId));
            requireEligible(run, basket);
            var owner = ownership.sourceOwner(sourceRunId);
            var health = requireHealthy(checkSource(run, basket.aliases(), owner, callerCredential));
            prepared = new PreparedSource(basket.resourceVersion(), run.getResourceVersion(), owner, health);
        }
        var checked = prepared;
        return caseWrites.execute(status -> addCaseLocked(basketId, sourceRunId, actor, checked));
    }

    private Basket addCaseLocked(UUID basketId, UUID sourceRunId, User actor, PreparedSource prepared) {
        if (prepared != null) {
            ownership.lockOwners(Set.of(prepared.owner()));
        }
        lockBasket(basketId);
        requireUnassigned(basketId);
        Basket basket = get(basketId);
        RunEntity run = runs.findByIdForUpdate(sourceRunId)
                .orElseThrow(() -> new NotFoundException("Source Run not found: " + sourceRunId));
        requireEligible(run, basket);
        BenchmarkSourceHealth health;
        if (prepared == null) {
            health = requireHealthy(inspect(run, basket.aliases(), null));
        } else {
            requireCurrentProjectAccess(basket.projectId(), actor.getId());
            ownership.requireRunOwner(sourceRunId, prepared.owner());
            if (prepared.basketVersion() != basket.resourceVersion() || prepared.runVersion() != run.getResourceVersion()) {
                throw new ConflictException("Benchmark basket or source changed before adding the case");
            }
            health = prepared.health();
        }
        String manifest = encode(health.manifest());
        Instant now = Instant.now();
        jdbc.update("INSERT INTO benchmark_basket_cases(id, basket_id, source_run_id, source_run_uuid, source_snapshot_hash, source_manifest_json, feature_request, checked_at, health_status, created_at) VALUES(?,?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID(), basketId, run.getId(), run.getId(), sha256(run.getFlowSnapshotJson().getBytes(StandardCharsets.UTF_8)),
                manifest, run.getFeatureRequest(), Timestamp.from(now), "HEALTHY", Timestamp.from(now));
        if (!run.isBenchmarkProtected()) {
            run.setBenchmarkProtected(true);
            runs.save(run);
            runs.flush();
        }
        jdbc.update("UPDATE benchmark_baskets SET updated_at=?, resource_version=resource_version+1 WHERE id=?", Timestamp.from(now), basketId);
        return get(basketId);
    }

    private void requireEligible(RunEntity run, Basket basket) {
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
        RunEntity run = runs.findById(sourceRunId).orElse(null);
        if (run == null) return new BenchmarkSourceHealth(Instant.now(), "UNAVAILABLE", "Source Run was explicitly purged", Map.of());
        List<String> normalized = normalizeAliases(aliases);
        return ownership == null ? inspect(run, normalized, null)
                : checkSource(run, normalized, ownership.sourceOwner(sourceRunId), callerCredential);
    }

    BenchmarkSourceHealth checkSource(RunEntity run, List<String> aliases, Identity owner, String callerCredential) {
        return sourceReader == null ? inspect(run, aliases, owner)
                : sourceReader.inspectSource(run.getId(), owner, run.getResourceVersion(), aliases, callerCredential);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public BenchmarkSourceHealth inspectOwnedSource(UUID runId, Identity owner, long sourceVersion, List<String> aliases, User actor) {
        if (ownership == null) {
            throw new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
        }
        RunEntity run = runs.findById(runId)
                .orElseThrow(() -> new NotFoundException("Source Run not found: " + runId));
        requireCurrentProjectAccess(run.getProjectId(), actor.getId());
        if (run.getResourceVersion() != sourceVersion) {
            throw new ConflictException("Benchmark source changed before verification");
        }
        if (run.isDebugMode() || !SOURCE_TYPES.contains(run.getLaunchSource())) {
            throw new ValidationException("Benchmark source must be a production Run");
        }
        return inspect(run, normalizeAliases(aliases), owner);
    }

    void requireCurrentProjectAccess(UUID projectId, UUID actorId) {
        var actor = users.findById(actorId)
                .filter(User::isEnabled)
                .filter(user -> user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR))
                .orElseThrow(() -> new ForbiddenException("Benchmark access is required"));
        authorization.requireProjectView(projectId, actor);
    }

    public String manifestChangeReason(String savedManifestJson, BenchmarkSourceHealth health) {
        if (!"HEALTHY".equals(health.status())) {
            return health.reason() == null ? "Source Run is unavailable" : health.reason();
        }
        try {
            if (json.readTree(savedManifestJson).equals(json.valueToTree(health.manifest()))) return null;
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            return "Stored Source Run manifest is invalid";
        }
        return "Source Run workspace contents changed since the manifest was saved";
    }

    public void lockBasket(UUID basketId) {
        List<UUID> rows = jdbc.query("SELECT id FROM benchmark_baskets WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), basketId);
        if (rows.isEmpty()) throw new NotFoundException("Benchmark basket not found: " + basketId);
    }

    @Transactional
    public Basket copy(UUID basketId, String actor) {
        lockBasket(basketId);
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

    private boolean isEligible(RunEntity run, UUID projectId, String flow, List<String> aliases) {
        if (!run.getProjectId().equals(projectId) || !flow.equals(run.getFlowCanonicalName())
                || run.getStatus() != RunStatus.COMPLETED || run.isDebugMode()
                || !SOURCE_TYPES.contains(run.getLaunchSource()) || run.getClearedAt() != null) return false;
        List<String> actual = runRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId()).stream()
                .map(RunRepositoryEntity::getAlias).sorted().toList();
        return actual.equals(aliases);
    }

    BenchmarkSourceHealth inspect(RunEntity run, List<String> aliases, Identity owner) {
        Instant checkedAt = Instant.now();
        try {
            if (run.getStatus() != RunStatus.COMPLETED || run.getClearedAt() != null) {
                throw new ConflictException("Source Run is not complete or workspace was cleaned");
            }
            Path root = ownership == null ? paths.resolveRunWorkspaceRoot(run) : ownership.workspace(run, owner);
            Path runtime = root.resolve(".hgsdlc");
            if (!Files.isDirectory(runtime, LinkOption.NOFOLLOW_LINKS)) {
                throw new ConflictException("Source Run .hgsdlc directory is missing");
            }
            List<RunRepositoryEntity> repositories = runRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
            if (!repositories.stream().map(RunRepositoryEntity::getAlias).sorted().toList().equals(aliases)) {
                throw new ConflictException("Source Run repository aliases changed");
            }
            Map<String, Object> repositoryManifest = new LinkedHashMap<>();
            for (RunRepositoryEntity repository : repositories) {
                String alias = repository.getAlias();
                Path repo = root.resolve(alias).normalize();
                Path git = repo.resolve(".git");
                if (!repo.startsWith(root)) {
                    throw new ConflictException("Repository path is outside the source Run: " + alias);
                }
                if (ownership != null) {
                    ownership.requireCanonicalDirectory(repo);
                    ownership.requireCanonicalDirectory(git);
                }
                if (!Files.isDirectory(git, LinkOption.NOFOLLOW_LINKS)
                        || Files.exists(git.resolve("objects/info/alternates"))) {
                    throw new ConflictException("Missing or non-self-contained local Git checkout: " + alias);
                }
                String base = repository.getBaseHeadSha();
                if (base == null || !base.matches("[0-9a-fA-F]{40,64}")) {
                    throw new ConflictException("Missing B[" + alias + "] base SHA");
                }
                git(run.getId(), repo, "cat-file", "-e", base + "^{commit}");
                String head = git(run.getId(), repo, "rev-parse", "HEAD");
                git(run.getId(), repo, "cat-file", "-e", head + "^{commit}");
                git(run.getId(), repo, "fsck", "--full", "--no-reflogs", "--no-dangling");
                if (!"false".equals(git(run.getId(), repo, "rev-parse", "--is-shallow-repository"))) {
                    throw new ConflictException("Shallow Git checkout is unsupported: " + alias);
                }
                repositoryManifest.put(alias, Map.of("base_sha", base, "head_sha", head,
                        "repository_path", repo.toString(),
                        "project_tree_sha256", checksumProjectTree(repo)));
            }
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("source_run_uuid", run.getId().toString());
            manifest.put("flow_snapshot_sha256", sha256(run.getFlowSnapshotJson().getBytes(StandardCharsets.UTF_8)));
            manifest.put("repositories", repositoryManifest);
            manifest.put("runtime_artifacts_sha256", checksumTree(runtime));
            return new BenchmarkSourceHealth(checkedAt, "HEALTHY", null, manifest);
        } catch (RunWorkerUnavailableException unavailable) {
            throw unavailable;
        } catch (IOException | RuntimeException ex) {
            return new BenchmarkSourceHealth(checkedAt, "UNAVAILABLE", ex.getMessage(), Map.of());
        }
    }

    private static Map<String, String> checksumTree(Path root) throws IOException {
        Map<String, String> checksums = new LinkedHashMap<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.comparing(Path::toString)).toList()) {
                if (Files.isSymbolicLink(file)) throw new IOException("Symlink in runtime artifacts: " + file);
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                try (InputStream input = Files.newInputStream(file)) {
                    MessageDigest digest = digest();
                    byte[] buffer = new byte[8192];
                    int length;
                    while ((length = input.read(buffer)) >= 0) digest.update(buffer, 0, length);
                    checksums.put(root.relativize(file).toString(), hex(digest.digest()));
                }
            }
        }
        return checksums;
    }

    private static String checksumProjectTree(Path root) throws IOException {
        MessageDigest tree = digest();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.sorted(Comparator.comparing(Path::toString)).toList()) {
                Path relative = root.relativize(file);
                if (relative.getNameCount() == 0 || relative.startsWith(".git") || relative.startsWith(".hgsdlc")) continue;
                if (Files.isSymbolicLink(file)) throw new IOException("Project checkout contains a symlink: " + file);
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                tree.update(relative.toString().getBytes(StandardCharsets.UTF_8));
                try (InputStream input = Files.newInputStream(file)) {
                    byte[] buffer = new byte[8192]; int n;
                    while ((n = input.read(buffer)) >= 0) tree.update(buffer, 0, n);
                }
            }
        }
        return hex(tree.digest());
    }

    private String git(UUID sourceRunId, Path repo, String... arguments) throws IOException {
        if (ownership != null) {
            return ownership.git(sourceRunId, repo, arguments);
        }
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(repo.toString());
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Local Git validation timed out: " + repo);
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) throw new IOException("Local Git validation failed: " + output);
            return output;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Local Git validation interrupted", ex);
        }
    }

    static List<String> normalizeAliases(List<String> aliases) {
        if (aliases == null || aliases.isEmpty()) throw new ValidationException("repository_aliases are required");
        TreeSet<String> result = new TreeSet<>();
        for (String alias : aliases) {
            if (alias == null || !alias.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
                throw new ValidationException("Invalid repository alias: " + alias);
            }
            if (!result.add(alias)) throw new ValidationException("Duplicate repository alias: " + alias);
        }
        return List.copyOf(result);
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
