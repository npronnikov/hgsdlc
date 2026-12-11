package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService.collectRepository;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService.hash;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService.hashTree;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService.requireChecksum;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService.requireLocalRepository;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceService.requireRealDirectory;

/** Collects and publishes evidence within the case's registered workspace. */
@Service
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkEvidenceService {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkEvidenceService.class);

    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final WorkerRegistryRepository registry;
    private final BenchmarkSourceWorkspace sourceWorkspace;
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository repositories;
    private final BenchmarkBasketService baskets;
    private final BenchmarkEvidenceService evidence;
    private final ProcessExecutionPort processes;
    private final BenchmarkWorkDispatcher dispatcher;
    private final OwnedBenchmarkDispatchRepository dispatch;
    private final ObjectMapper json;

    private record Case(UUID id, UUID benchmarkRunId, int ordinal, UUID projectId, UUID sourceId, UUID candidateId,
                        String manifestJson, String configJson) {}

    private record Claim(Case item, Identity owner, UUID token) {}

    private record SavedEvidence(String root, String manifest, String hash) {}

    private record FrozenEvidence(Path root, String manifest, String hash, String metrics) {}

    @Scheduled(fixedDelayString = "${benchmark.evidence-interval-ms:10000}",
            initialDelayString = "${benchmark.evidence-initial-delay-ms:18000}")
    public void collectPending() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        var pending = jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.ordinal, r.project_id, c.source_run_id, c.candidate_run_id,
                    c.source_manifest_json, r.config_json
                FROM benchmark_run_cases c JOIN benchmark_runs r ON r.id=c.benchmark_run_id
                WHERE c.worker_id=? AND r.status='RUNNING' AND c.status IN ('EVIDENCE_PENDING','EVIDENCE_COLLECTING')
                    AND (c.dispatch_lease_until IS NULL OR c.dispatch_lease_until <= clock_timestamp())
                ORDER BY r.started_at, c.ordinal, c.id
                """, (row, index) -> new Case(row.getObject("id", UUID.class), row.getObject("benchmark_run_id", UUID.class),
                row.getInt("ordinal"), row.getObject("project_id", UUID.class), row.getObject("source_run_id", UUID.class),
                row.getObject("candidate_run_id", UUID.class), row.getString("source_manifest_json"),
                row.getString("config_json")), local.identity().workerId());
        for (Case item : pending) {
            if (!local.acceptsWork()) return;
            dispatcher.submit(item.id(), false, () -> collectIfReady(local, item));
        }
    }

    private void collectIfReady(WorkerRegistrationSession local, Case item) {
        if (!local.acceptsWork()) return;
        try (var writer = activities.getObject().enterWriter(item.id())) {
            Claim claim = new Claim(item, local.identity(), UUID.randomUUID());
            if (!claim(claim)) return;
            try {
                collect(local, claim);
            } catch (RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException | ProcessCancelledException stopped) {
                log.debug("Benchmark evidence deferred for case {}", item.id());
            } catch (IOException | RuntimeException failure) {
                log.warn("Benchmark evidence failed for case {} ({})", item.id(), failure.getClass().getSimpleName());
                if (!Thread.currentThread().isInterrupted() && local.acceptsWork()) fail(claim, failure.getMessage());
            }
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            log.debug("Benchmark evidence deferred for case {}", item.id());
        }
    }

    private boolean claim(Claim claim) {
        Case item = claim.item();
        return Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(ignored ->
                lockOwnerAndParent(claim) && jdbc.update("""
                        UPDATE benchmark_run_cases SET status='EVIDENCE_COLLECTING', dispatch_token=?,
                            dispatch_lease_until=clock_timestamp() + interval '30' minute, resource_version=resource_version+1
                        WHERE id=? AND benchmark_run_id=? AND worker_id=?
                            AND source_run_id IS NOT DISTINCT FROM ? AND candidate_run_id IS NOT DISTINCT FROM ?
                            AND status IN ('EVIDENCE_PENDING','EVIDENCE_COLLECTING')
                            AND (dispatch_lease_until IS NULL OR dispatch_lease_until <= clock_timestamp())
                        """, claim.token(), item.id(), item.benchmarkRunId(), claim.owner().workerId(),
                        item.sourceId(), item.candidateId()) == 1));
    }

    private boolean lockOwnerAndParent(Claim claim) {
        return registry.lockReadyIncarnations(Set.of(claim.owner())) && !jdbc.queryForList("""
                SELECT id FROM benchmark_runs WHERE id=? AND project_id=? AND status='RUNNING' FOR UPDATE
                """, UUID.class, claim.item().benchmarkRunId(), claim.item().projectId()).isEmpty();
    }

    private static final String CURRENT_CASE = """
            c.id=? AND c.benchmark_run_id=? AND c.worker_id=?
            AND c.source_run_id IS NOT DISTINCT FROM ? AND c.candidate_run_id IS NOT DISTINCT FROM ?
            AND c.status='EVIDENCE_COLLECTING' AND c.dispatch_token=? AND c.dispatch_lease_until > clock_timestamp()
            """;

    private Object[] currentArguments(Claim claim) {
        Case item = claim.item();
        return new Object[]{item.id(), item.benchmarkRunId(), claim.owner().workerId(),
                item.sourceId(), item.candidateId(), claim.token()};
    }

    private boolean isCurrent(Claim claim) {
        var args = new ArrayList<Object>(List.of(claim.owner().incarnationId()));
        Collections.addAll(args, currentArguments(claim));
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM benchmark_run_cases c
                    JOIN benchmark_runs b ON b.id=c.benchmark_run_id
                    JOIN run_workers w ON w.worker_id=c.worker_id
                    WHERE b.status='RUNNING' AND w.state='READY' AND w.incarnation_id=? AND
                """ + CURRENT_CASE + ")", Boolean.class, args.toArray()));
    }

    private void collect(WorkerRegistrationSession local, Claim claim) throws IOException {
        Runnable requireCurrent = () -> {
            if (Thread.currentThread().isInterrupted() || !local.acceptsWork() || !isCurrent(claim)) {
                throw new RunWorkerUnavailableException("The benchmark evidence claim is no longer current");
            }
        };
        Case item = claim.item();
        requireCurrent.run();
        if (item.sourceId() == null || item.candidateId() == null) {
            throw new IOException("Source or candidate Run was explicitly purged");
        }
        RunEntity source = requireCompletedRun(item.sourceId(), item.projectId());
        RunEntity candidate = requireCompletedRun(item.candidateId(), item.projectId());
        if (source.getId().equals(candidate.getId()) || candidate.getLaunchSource() != RunLaunchSource.BENCHMARK
                || !candidate.isBenchmarkProtected()) {
            throw new IOException("Invalid candidate Run for evidence collection");
        }

        try (var sourceWriter = activities.getObject().enterWriter(source.getId());
                var candidateWriter = activities.getObject().enterWriter(candidate.getId())) {
            var owner = claim.owner();
            Path workspace = registry.findByWorkerId(owner.workerId())
                    .filter(row -> row.state() == State.READY && row.registration().identity().equals(owner))
                    .map(row -> Path.of(row.registration().workspaceRoot()).toAbsolutePath().normalize())
                    .orElseThrow(() -> new RunWorkerUnavailableException("The benchmark evidence worker is unavailable"));
            Path sourceRoot = workspace.resolve(source.getId().toString());
            Path candidateRoot = workspace.resolve(candidate.getId().toString());

            requireCurrent.run();
            if (!sourceRoot.toString().equals(source.getWorkspaceRoot())
                    || !candidateRoot.toString().equals(candidate.getWorkspaceRoot())) {
                throw new IOException("Benchmark Run workspace does not match the registered worker");
            }
            sourceWorkspace.workspace(source, owner);
            sourceWorkspace.workspace(candidate, owner);
            requireRealDirectory(sourceRoot.resolve(".hgsdlc"));
            requireRealDirectory(candidateRoot.resolve(".hgsdlc"));
            List<String> aliases = requireAliases(item, candidate);
            JsonNode frozenSource = json.readTree(item.manifestJson()).path("repositories");

            for (String alias : aliases) {
                requireCurrent.run();
                Path sourceRepo = sourceRoot.resolve(alias);
                if (!sourceRepo.toString().equals(frozenSource.path(alias).path("repository_path").asText())) {
                    throw new IOException("Source repository path differs from the frozen source: " + alias);
                }
                requireLocalRepository(sourceRepo);
                requireLocalRepository(candidateRoot.resolve(alias));
            }
            var health = baskets.inspect(source, aliases, owner);
            String changeReason = baskets.manifestChangeReason(item.manifestJson(), health);
            if (changeReason != null) {
                throw new IOException("Source Run health changed: " + changeReason);
            }

            requireCurrent.run();
            Path parent = createCanonicalDirectory(createCanonicalDirectory(workspace.resolve("benchmark-evidence"))
                    .resolve(item.benchmarkRunId().toString()));
            Path root = parent.resolve("case-" + item.ordinal());
            SavedEvidence saved = jdbc.query("""
                    SELECT root_path, manifest_json, manifest_sha256 FROM benchmark_case_evidence WHERE run_case_id=?
                    """, (row, index) -> new SavedEvidence(row.getString(1), row.getString(2), row.getString(3)),
                    item.id()).stream().findFirst().orElse(null);
            if (saved != null && !root.toString().equals(saved.root())) {
                throw new IOException("Saved evidence path differs from the registered worker's case path");
            }

            requireCurrent.run();
            if (saved == null) {
                createCanonicalDirectory(root);
            } else {
                requireRealDirectory(root);
            }
            Path judge = root.resolve("judge");
            boolean frozenFilesExist = Files.exists(judge, LinkOption.NOFOLLOW_LINKS);
            if (saved != null && !frozenFilesExist) throw new IOException("Frozen evidence directory is unavailable");

            Path staged = Files.createTempDirectory(root, ".evidence-");
            FrozenEvidence frozen;
            try {
                Path scratch = Files.createDirectory(staged.resolve("git"));
                if (frozenFilesExist) {
                    frozen = inspectFrozen(claim, root, sourceRoot, candidateRoot, frozenSource, aliases, saved,
                            scratch, requireCurrent);
                } else {
                    collectFiles(claim, staged, scratch, sourceRoot, candidateRoot, frozenSource, aliases, requireCurrent);
                    frozen = readFrozen(root, staged);
                    requireCurrent.run();
                    requireRealDirectory(root);
                    // Publish the complete judge directory at once, with all staging kept within the case cleanup target.
                    Files.move(staged.resolve("judge"), judge, StandardCopyOption.ATOMIC_MOVE);
                }
            } finally {
                FileSystemUtils.deleteRecursively(staged);
            }
            requireCurrent.run();
            publish(claim, frozen, source, candidate);
        }
    }

    private RunEntity requireCompletedRun(UUID id, UUID projectId) throws IOException {
        var run = runs.findById(id).orElseThrow(() -> new IOException("Benchmark Run is unavailable"));
        if (!projectId.equals(run.getProjectId()) || run.getStatus() != RunStatus.COMPLETED || run.getClearedAt() != null) {
            throw new IOException("Benchmark Run is incomplete or its workspace is unavailable");
        }
        return run;
    }

    private List<String> requireAliases(Case item, RunEntity candidate) throws IOException {
        var type = json.getTypeFactory().constructCollectionType(List.class, String.class);
        List<String> aliases = BenchmarkBasketService.normalizeAliases(
                json.convertValue(json.readTree(item.configJson()).path("repository_aliases"), type));
        var configured = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(candidate.getId());
        if (!configured.stream().map(RunRepositoryEntity::getAlias).sorted().toList().equals(aliases)) {
            throw new IOException("Candidate Run repository aliases differ from the case");
        }
        var frozen = json.readTree(item.manifestJson()).path("repositories");
        for (var repo : configured) {
            if (!frozen.path(repo.getAlias()).path("base_sha").asText("").equalsIgnoreCase(repo.getBaseHeadSha())) {
                throw new IOException("Candidate Run base differs from the case: " + repo.getAlias());
            }
        }
        return aliases;
    }

    private static Path createCanonicalDirectory(Path path) throws IOException {
        try {
            Files.createDirectory(path);
        } catch (FileAlreadyExistsException exists) {
            // Validate an existing directory before using it as a parent.
        }
        requireRealDirectory(path);
        return path;
    }

    private void collectFiles(Claim claim, Path staged, Path scratch, Path sourceRoot, Path candidateRoot,
            JsonNode frozenSource, List<String> aliases, Runnable requireCurrent) throws IOException {
        Path judge = Files.createDirectory(staged.resolve("judge"));
        Path patches = Files.createDirectory(judge.resolve("patches"));
        var aliasManifest = new LinkedHashMap<String, Object>();
        for (String alias : aliases) {
            String base = frozenSource.path(alias).path("base_sha").asText("");
            UUID caseId = claim.item().id();
            var source = collectRepository(processes, caseId, scratch, sourceRoot.resolve(alias), base, requireCurrent);
            var candidate = collectRepository(processes, caseId, scratch, candidateRoot.resolve(alias), base, requireCurrent);
            if (!source.head().equals(frozenSource.path(alias).path("head_sha").asText())) {
                throw new IOException("Source HEAD differs from the frozen source: " + alias);
            }
            Path sourceFile = Files.writeString(patches.resolve(alias + "-base.patch"), source.patch());
            Path candidateFile = Files.writeString(patches.resolve(alias + "-challenger.patch"), candidate.patch());
            aliasManifest.put(alias, Map.of("base_sha", base, "source_head_sha", source.head(),
                    "candidate_head_sha", candidate.head(), "base_patch_sha256", hash(sourceFile),
                    "challenger_patch_sha256", hash(candidateFile)));
        }
        var item = claim.item();
        Path metrics = Files.writeString(judge.resolve("process-metrics.json"),
                json.writeValueAsString(evidence.metrics(item.sourceId(), item.candidateId())));
        var manifest = new LinkedHashMap<String, Object>();
        manifest.put("storage_mode", "RUN_WORKSPACES");
        manifest.put("source_workspace", sourceRoot.toString());
        manifest.put("candidate_workspace", candidateRoot.toString());
        manifest.put("source_run_uuid", item.sourceId().toString());
        manifest.put("candidate_run_uuid", item.candidateId().toString());
        manifest.put("source_runtime_sha256", hashTree(sourceRoot.resolve(".hgsdlc"), true));
        manifest.put("candidate_runtime_sha256", hashTree(candidateRoot.resolve(".hgsdlc"), true));
        manifest.put("aliases", aliasManifest);
        manifest.put("process_metrics_sha256", hash(metrics));
        Files.writeString(judge.resolve("evidence-manifest.json"), json.writeValueAsString(manifest));
    }

    private FrozenEvidence inspectFrozen(Claim claim, Path root, Path sourceRoot, Path candidateRoot,
            JsonNode frozenSource, List<String> aliases, SavedEvidence saved, Path scratch, Runnable requireCurrent)
            throws IOException {
        FrozenEvidence frozen = readFrozen(root, root);
        if (saved != null && (!frozen.hash().equals(saved.hash()) || !frozen.manifest().equals(saved.manifest()))) {
            throw new IOException("Frozen evidence differs from the database manifest");
        }
        JsonNode manifest = json.readTree(frozen.manifest());
        var item = claim.item();
        if (!"RUN_WORKSPACES".equals(manifest.path("storage_mode").asText())
                || !sourceRoot.toString().equals(manifest.path("source_workspace").asText())
                || !candidateRoot.toString().equals(manifest.path("candidate_workspace").asText())
                || !item.sourceId().toString().equals(manifest.path("source_run_uuid").asText())
                || !item.candidateId().toString().equals(manifest.path("candidate_run_uuid").asText())) {
            throw new IOException("Frozen evidence refers to different Run inputs");
        }
        if (!hashTree(sourceRoot.resolve(".hgsdlc"), true).equals(manifest.path("source_runtime_sha256").asText())
                || !hashTree(candidateRoot.resolve(".hgsdlc"), true).equals(manifest.path("candidate_runtime_sha256").asText())) {
            throw new IOException("Benchmark Run runtime differs from frozen evidence");
        }
        Path judge = root.resolve("judge");
        Path patches = judge.resolve("patches");
        requireRealDirectory(patches);
        requireFrozenChecksum(judge.resolve("process-metrics.json"), manifest.path("process_metrics_sha256").asText());
        var aliasesManifest = manifest.path("aliases");
        if (!aliasesManifest.isObject() || aliasesManifest.size() != aliases.size()) {
            throw new IOException("Frozen evidence repository aliases differ from the case");
        }
        for (String alias : aliases) {
            var repo = aliasesManifest.path(alias);
            var source = frozenSource.path(alias);
            if (!repo.isObject() || !repo.path("base_sha").asText().equals(source.path("base_sha").asText())
                    || !repo.path("source_head_sha").asText().equals(source.path("head_sha").asText())) {
                throw new IOException("Frozen evidence differs from the case for repository " + alias);
            }
            requireFrozenChecksum(patches.resolve(alias + "-base.patch"), repo.path("base_patch_sha256").asText());
            requireFrozenChecksum(patches.resolve(alias + "-challenger.patch"), repo.path("challenger_patch_sha256").asText());
        }
        BenchmarkEvidenceService.verifyLiveRepositories(processes, item.id(), scratch, sourceRoot, candidateRoot,
                aliasesManifest, requireCurrent);
        return frozen;
    }

    private static FrozenEvidence readFrozen(Path root, Path directory) throws IOException {
        requireRealDirectory(directory.resolve("judge"));
        Path manifest = directory.resolve("judge/evidence-manifest.json");
        Path metrics = directory.resolve("judge/process-metrics.json");
        requireRegularFile(manifest);
        requireRegularFile(metrics);
        return new FrozenEvidence(root, Files.readString(manifest), hash(manifest), Files.readString(metrics));
    }

    private static void requireFrozenChecksum(Path file, String checksum) throws IOException {
        requireRegularFile(file);
        requireChecksum(file, checksum);
    }

    private static void requireRegularFile(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Missing or redirected benchmark evidence file: " + file.getFileName());
        }
    }

    private void publish(Claim claim, FrozenEvidence frozen, RunEntity source, RunEntity candidate) {
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
            if (!lockCurrent(claim)) return;
            UUID caseId = claim.item().id();
            if (jdbc.queryForList("SELECT id FROM benchmark_case_evidence WHERE run_case_id=?", UUID.class, caseId).isEmpty()) {
                jdbc.update("""
                        INSERT INTO benchmark_case_evidence(id, run_case_id, root_path, manifest_json, manifest_sha256, created_at)
                        VALUES(?,?,?,?,?,clock_timestamp())
                        """, UUID.randomUUID(), caseId, frozen.root().toString(), frozen.manifest(), frozen.hash());
            }
            var storedMetrics = jdbc.queryForList("SELECT metrics_json FROM benchmark_process_metrics WHERE run_case_id=?",
                    String.class, caseId);
            if (storedMetrics.isEmpty()) {
                jdbc.update("""
                        INSERT INTO benchmark_process_metrics(id, run_case_id, metrics_json, computed_at)
                        VALUES(?,?,?,clock_timestamp())
                        """, UUID.randomUUID(), caseId, frozen.metrics());
            } else if (!frozen.metrics().equals(storedMetrics.getFirst())) {
                throw new IllegalStateException("Frozen evidence metrics differ from the database");
            }
            int updated = jdbc.update("""
                    UPDATE benchmark_run_cases SET status='JUDGING', judge_status='PENDING',
                        availability_status='HEALTHY', health_reason=NULL, health_checked_at=clock_timestamp(),
                        error_code=NULL, error_message=NULL, dispatch_token=NULL, dispatch_lease_until=NULL,
                        resource_version=resource_version+1
                    WHERE id=? AND dispatch_lease_until > clock_timestamp()
                      AND EXISTS(SELECT 1 FROM runs WHERE id=? AND worker_id=? AND project_id=?
                          AND status='COMPLETED' AND cleared_at IS NULL AND resource_version=? AND workspace_root=?)
                      AND EXISTS(SELECT 1 FROM runs WHERE id=? AND worker_id=? AND project_id=?
                          AND status='COMPLETED' AND cleared_at IS NULL AND resource_version=? AND workspace_root=?)
                    """, caseId, source.getId(), claim.owner().workerId(), claim.item().projectId(),
                    source.getResourceVersion(), source.getWorkspaceRoot(), candidate.getId(), claim.owner().workerId(),
                    claim.item().projectId(), candidate.getResourceVersion(), candidate.getWorkspaceRoot());
            if (updated != 1) throw new RunWorkerUnavailableException("The benchmark evidence claim is no longer current");
        });
    }

    private boolean lockCurrent(Claim claim) {
        return lockOwnerAndParent(claim) && !jdbc.queryForList(
                "SELECT c.id FROM benchmark_run_cases c WHERE " + CURRENT_CASE + " FOR UPDATE", UUID.class,
                currentArguments(claim)).isEmpty();
    }

    private void fail(Claim claim, String failure) {
        String reason = failure == null || failure.isBlank() ? "Evidence collection failed" : failure;
        new TransactionTemplate(transactions).executeWithoutResult(ignored -> {
            if (!lockCurrent(claim)) return;
            int updated = jdbc.update("""
                    UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED', judge_status='NOT_RUN',
                        error_code='EVIDENCE_FAILED', error_message=?, availability_status='UNAVAILABLE',
                        health_reason=?, health_checked_at=clock_timestamp(), finished_at=clock_timestamp(),
                        dispatch_token=NULL, dispatch_lease_until=NULL, resource_version=resource_version+1
                    WHERE id=? AND dispatch_lease_until > clock_timestamp()
                    """, reason, reason, claim.item().id());
            if (updated == 1) dispatch.finishParentIfTerminal(claim.item().benchmarkRunId());
        });
    }
}
