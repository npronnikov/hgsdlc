package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class BenchmarkEvidenceService {
    private static final Logger log = LoggerFactory.getLogger(BenchmarkEvidenceService.class);
    private final JdbcTemplate jdbc;
    private final ExecutionRunRepository runs;
    private final BenchmarkBasketService baskets;
    private final RunWorkspacePaths paths;
    private final SettingsService settings;
    private final ObjectMapper json;
    private final PlatformTransactionManager transactionManager;

    private record Case(UUID id, UUID benchmarkRunId, int ordinal, UUID sourceId, UUID candidateId,
                        String manifestJson, String aliasesJson) {}

    private record SavedEvidence(String root, String manifestHash) {}

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean ownerSchemaEnabled;

    @Scheduled(fixedDelayString = "${benchmark.evidence-interval-ms:10000}",
            initialDelayString = "${benchmark.evidence-initial-delay-ms:18000}")
    public void collectPending() {
        if (ownerSchemaEnabled) {
            return;
        }
        List<Case> pending = jdbc.query("""
                SELECT c.id, c.benchmark_run_id, c.ordinal, c.source_run_id, c.candidate_run_id,
                       c.source_manifest_json, r.config_json AS repository_aliases_json
                FROM benchmark_run_cases c JOIN benchmark_runs r ON r.id=c.benchmark_run_id
                WHERE r.status='RUNNING' AND c.status IN ('EVIDENCE_PENDING','EVIDENCE_COLLECTING')
                  AND (c.dispatch_lease_until IS NULL OR c.dispatch_lease_until < ?)
                ORDER BY r.started_at, c.ordinal
                """, (rs, row) -> new Case(rs.getObject("id", UUID.class), rs.getObject("benchmark_run_id", UUID.class),
                rs.getInt("ordinal"), rs.getObject("source_run_id", UUID.class), rs.getObject("candidate_run_id", UUID.class),
                rs.getString("source_manifest_json"), rs.getString("repository_aliases_json")), Timestamp.from(Instant.now()));
        for (Case item : pending) {
            UUID token = UUID.randomUUID();
            int claimed = jdbc.update("""
                    UPDATE benchmark_run_cases SET status='EVIDENCE_COLLECTING', dispatch_token=?, dispatch_lease_until=?
                    WHERE id=? AND status IN ('EVIDENCE_PENDING','EVIDENCE_COLLECTING')
                      AND (dispatch_lease_until IS NULL OR dispatch_lease_until < ?)
                    """, token, Timestamp.from(Instant.now().plus(30, ChronoUnit.MINUTES)), item.id(), Timestamp.from(Instant.now()));
            if (claimed == 0) continue;
            try { collect(item, token); }
            catch (Exception ex) {
                log.error("benchmark_evidence_failed case_id={}", item.id(), ex);
                String reason = ex.getMessage() == null || ex.getMessage().isBlank() ? "Evidence collection failed" : ex.getMessage();
                jdbc.update("""
                        UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED', judge_status='NOT_RUN',
                            error_code='EVIDENCE_FAILED', error_message=?, availability_status='UNAVAILABLE',
                            health_reason=?, health_checked_at=?, dispatch_token=NULL, dispatch_lease_until=NULL
                        WHERE id=? AND dispatch_token=? AND status='EVIDENCE_COLLECTING'
                        """, reason, reason, Timestamp.from(Instant.now()), item.id(), token);
            }
        }
    }

    private void collect(Case item, UUID token) throws Exception {
        if (item.sourceId() == null || item.candidateId() == null) throw new IOException("Source or candidate Run was explicitly purged");
        RunEntity source = runs.findById(item.sourceId()).orElseThrow(() -> new IOException("Source Run is unavailable"));
        RunEntity candidate = runs.findById(item.candidateId()).orElseThrow(() -> new IOException("Candidate Run is unavailable"));
        if (candidate.getStatus() != RunStatus.COMPLETED || candidate.getClearedAt() != null) {
            throw new IOException("Candidate Run is not complete or workspace is unavailable");
        }
        List<String> aliases = json.convertValue(json.readTree(item.aliasesJson()).path("repository_aliases"),
                json.getTypeFactory().constructCollectionType(List.class, String.class));
        var health = baskets.health(source.getId(), aliases);
        String changeReason = baskets.manifestChangeReason(item.manifestJson(), health);
        if (changeReason != null) {
            throw new IOException("Source Run health changed: " + changeReason);
        }
        Path sourceRoot = paths.resolveRunWorkspaceRoot(source).toAbsolutePath().normalize();
        Path candidateRoot = paths.resolveRunWorkspaceRoot(candidate).toAbsolutePath().normalize();
        if (!Files.isDirectory(candidateRoot.resolve(".hgsdlc"))) throw new IOException("Candidate .hgsdlc is missing");
        SavedEvidence saved = jdbc.query("SELECT root_path, manifest_sha256 FROM benchmark_case_evidence WHERE run_case_id=?",
                (rs, row) -> new SavedEvidence(rs.getString(1), rs.getString(2)), item.id()).stream().findFirst().orElse(null);
        Path finalRoot = saved == null ? Path.of(settings.getWorkspaceRoot()).toAbsolutePath().normalize()
                .resolve("benchmark-evidence").resolve(item.benchmarkRunId().toString()).resolve("case-" + item.ordinal())
                : Path.of(saved.root()).toAbsolutePath().normalize();
        if (saved != null && !Files.isDirectory(finalRoot)) throw new IOException("Frozen evidence directory is unavailable");
        if (!Files.exists(finalRoot)) {
            Files.createDirectories(finalRoot.getParent());
            Path temp = finalRoot.getParent().resolve(".case-" + item.ordinal() + "-" + UUID.randomUUID());
            Files.createDirectories(temp);
            try {
                Path judge = temp.resolve("judge");
                Files.createDirectories(judge.resolve("patches"));
                JsonNode sourceManifest = json.readTree(item.manifestJson());
                Map<String, Object> aliasManifest = new LinkedHashMap<>();
                for (String alias : aliases) {
                    String base = sourceManifest.path("repositories").path(alias).path("base_sha").asText(null);
                    if (base == null) throw new IOException("B[" + alias + "] is missing");
                    Path sourceRepo = sourceRoot.resolve(alias);
                    Path candidateRepo = candidateRoot.resolve(alias);
                    String sourceHead = git(sourceRepo, "rev-parse", "HEAD");
                    String candidateHead = git(candidateRepo, "rev-parse", "HEAD");
                    git(sourceRepo, "cat-file", "-e", base + "^{commit}");
                    git(candidateRepo, "cat-file", "-e", base + "^{commit}");
                    String sourcePatch = patch(sourceRepo, base);
                    String candidatePatch = patch(candidateRepo, base);
                    Path sourcePatchFile = judge.resolve("patches").resolve(alias + "-base.patch");
                    Path candidatePatchFile = judge.resolve("patches").resolve(alias + "-challenger.patch");
                    Files.writeString(sourcePatchFile, sourcePatch, StandardCharsets.UTF_8);
                    Files.writeString(candidatePatchFile, candidatePatch, StandardCharsets.UTF_8);
                    aliasManifest.put(alias, Map.of("base_sha", base, "source_head_sha", sourceHead,
                            "candidate_head_sha", candidateHead, "base_patch_sha256", hash(sourcePatchFile),
                            "challenger_patch_sha256", hash(candidatePatchFile)));
                }
                Map<String, Object> metrics = metrics(source.getId(), candidate.getId());
                Files.writeString(judge.resolve("process-metrics.json"), json.writeValueAsString(metrics), StandardCharsets.UTF_8);
                Map<String, Object> manifest = new LinkedHashMap<>();
                manifest.put("storage_mode", "RUN_WORKSPACES");
                manifest.put("source_workspace", sourceRoot.toString());
                manifest.put("candidate_workspace", candidateRoot.toString());
                manifest.put("source_run_uuid", source.getId().toString());
                manifest.put("candidate_run_uuid", candidate.getId().toString());
                manifest.put("source_runtime_sha256", hashTree(sourceRoot.resolve(".hgsdlc")));
                manifest.put("candidate_runtime_sha256", hashTree(candidateRoot.resolve(".hgsdlc")));
                manifest.put("aliases", aliasManifest);
                manifest.put("process_metrics_sha256", hash(judge.resolve("process-metrics.json")));
                Files.writeString(judge.resolve("evidence-manifest.json"), json.writeValueAsString(manifest), StandardCharsets.UTF_8);
                BenchmarkJudgeWorkspace.prepare(temp, json);
                Files.move(temp, finalRoot, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ex) {
                deleteTree(temp);
                throw ex;
            }
        }
        Path manifestFile = finalRoot.resolve("judge/evidence-manifest.json");
        validateEvidence(finalRoot, item, aliases, saved);
        BenchmarkJudgeWorkspace.prepare(finalRoot, json);
        String manifestJson = Files.readString(manifestFile);
        String manifestHash = hash(manifestFile);
        String metricsJson = Files.readString(finalRoot.resolve("judge/process-metrics.json"));
        // Publish DB records and the next stage together, only while this worker owns the case.
        new TransactionTemplate(transactionManager).executeWithoutResult(ignored -> {
            if (jdbc.query("SELECT id FROM benchmark_run_cases WHERE id=? AND dispatch_token=? AND status='EVIDENCE_COLLECTING' FOR UPDATE",
                    (rs, row) -> rs.getObject(1, UUID.class), item.id(), token).isEmpty()) return;
            completeCollection(item, finalRoot, manifestJson, manifestHash, metricsJson);
        });
    }

    private void completeCollection(Case item, Path finalRoot, String manifestJson, String manifestHash, String metricsJson) {
        Integer evidenceCount = jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_case_evidence WHERE run_case_id=?", Integer.class, item.id());
        if (evidenceCount == null || evidenceCount == 0) {
            jdbc.update("INSERT INTO benchmark_case_evidence(id, run_case_id, root_path, manifest_json, manifest_sha256, created_at) VALUES(?,?,?,?,?,?)",
                    UUID.randomUUID(), item.id(), finalRoot.toString(), manifestJson, manifestHash, Timestamp.from(Instant.now()));
        }
        Integer metricsCount = jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_process_metrics WHERE run_case_id=?", Integer.class, item.id());
        if (metricsCount == null || metricsCount == 0) {
            jdbc.update("INSERT INTO benchmark_process_metrics(id, run_case_id, metrics_json, computed_at) VALUES(?,?,?,?)",
                    UUID.randomUUID(), item.id(), metricsJson, Timestamp.from(Instant.now()));
        }
        jdbc.update("""
                UPDATE benchmark_run_cases SET status='JUDGING', judge_status='PENDING',
                    availability_status='HEALTHY', health_reason=NULL, health_checked_at=?,
                    error_code=NULL, error_message=NULL, dispatch_token=NULL, dispatch_lease_until=NULL
                WHERE id=?
                """, Timestamp.from(Instant.now()), item.id());
    }

    private void validateEvidence(Path root, Case item, List<String> aliases, SavedEvidence saved) throws IOException {
        Path judge = root.resolve("judge");
        Path manifestFile = judge.resolve("evidence-manifest.json");
        if (!Files.isRegularFile(manifestFile)) throw new IOException("Frozen evidence manifest is missing");
        if (saved != null && !hash(manifestFile).equals(saved.manifestHash())) {
            throw new IOException("Frozen evidence manifest checksum differs from the saved evidence");
        }
        JsonNode manifest = json.readTree(Files.readString(manifestFile));
        if (manifest == null || !item.sourceId().toString().equals(manifest.path("source_run_uuid").asText())
                || !item.candidateId().toString().equals(manifest.path("candidate_run_uuid").asText())) {
            throw new IOException("Frozen evidence belongs to different source or candidate Runs");
        }
        requireChecksum(judge.resolve("process-metrics.json"), manifest.path("process_metrics_sha256").asText());
        JsonNode sourceManifest = json.readTree(item.manifestJson());
        for (String alias : aliases) {
            JsonNode repository = manifest.path("aliases").path(alias);
            if (!repository.path("base_sha").asText().equals(sourceManifest.path("repositories").path(alias).path("base_sha").asText())) {
                throw new IOException("Frozen evidence base differs from the case for repository " + alias);
            }
            requireChecksum(judge.resolve("patches/" + alias + "-base.patch"), repository.path("base_patch_sha256").asText());
            requireChecksum(judge.resolve("patches/" + alias + "-challenger.patch"), repository.path("challenger_patch_sha256").asText());
        }
    }

    static void requireChecksum(Path file, String expected) throws IOException {
        if (!Files.isRegularFile(file) || !hash(file).equals(expected)) {
            throw new IOException("Frozen evidence file is missing or changed: " + file.getFileName());
        }
    }

    Map<String, Object> metrics(UUID source, UUID candidate) {
        return Map.of("reference", metricsFor(source), "challenger", metricsFor(candidate));
    }

    private Map<String, Object> metricsFor(UUID runId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("node_executions", jdbc.queryForObject("SELECT COUNT(*) FROM node_executions WHERE run_id=?", Integer.class, runId));
        result.put("gate_instances", jdbc.queryForObject("SELECT COUNT(*) FROM gate_instances WHERE run_id=?", Integer.class, runId));
        result.put("rework_events", jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE run_id=? AND event_type LIKE '%rework%'", Integer.class, runId));
        result.put("takeover_events", jdbc.queryForObject("SELECT COUNT(*) FROM audit_events WHERE run_id=? AND event_type LIKE '%takeover%'", Integer.class, runId));
        return result;
    }

    @FunctionalInterface
    private interface Git {
        String run(boolean allowDifference, String... arguments) throws IOException;
    }

    private static String patch(Path repository, String base) throws IOException {
        return patch(repository, base, false, (allowDifference, arguments) -> {
            List<String> command = new ArrayList<>(List.of("git", "-C", repository.toString()));
            command.addAll(List.of(arguments));
            return command(command, allowDifference);
        });
    }

    private static String patch(Path repository, String base, boolean owned, Git git) throws IOException {
        StringBuilder output = new StringBuilder();
        output.append("# tracked and staged relative to ").append(base).append('\n');
        var diff = new ArrayList<>(List.of("diff", "--binary"));
        if (owned) {
            diff.addAll(List.of("--no-ext-diff", "--no-textconv"));
        }
        diff.addAll(List.of(base, "--", ".", ":(exclude).hgsdlc/**"));
        output.append(git.run(false, diff.toArray(String[]::new)));
        output.append("\n# untracked project files\n");
        String names = git.run(false, "ls-files", "--others", "--exclude-standard", "-z");
        for (String name : names.split("\u0000")) {
            if (name.isBlank() || name.equals(".hgsdlc") || name.startsWith(".hgsdlc/")) continue;
            Path file = repository.resolve(name).normalize();
            if (!file.startsWith(repository)) throw new IOException("Untracked file escapes repository");
            output.append(git.run(true, "diff", "--no-index", "--binary", "--", "/dev/null", file.toString()));
        }
        return output.toString();
    }

    static void requireLocalRepository(Path repo) throws IOException {
        Path git = repo.resolve(".git");
        Path objects = git.resolve("objects");
        requireRealDirectory(repo);
        requireRealDirectory(git);
        requireRealDirectory(objects);
        for (Path dir : List.of(objects.resolve("info"), objects.resolve("pack"))) {
            if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) requireRealDirectory(dir);
        }
        if (Files.exists(git.resolve("commondir"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(objects.resolve("info/alternates"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(objects.resolve("info/http-alternates"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Benchmark Git checkout uses an external object store: " + repo.getFileName());
        }
        try (var files = Files.walk(repo)) {
            if (files.anyMatch(Files::isSymbolicLink)) {
                throw new IOException("Benchmark Git checkout contains a symbolic link: " + repo.getFileName());
            }
        }
    }

    static void requireRealDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !directory.equals(directory.toRealPath())) {
            throw new IOException("Missing or redirected benchmark directory: " + directory.getFileName());
        }
    }

    record RepositoryEvidence(String head, String patch) {}

    static RepositoryEvidence collectRepository(ProcessExecutionPort processes, UUID caseId, Path scratch,
            Path repo, String base, Runnable requireCurrent) throws IOException {
        requireCurrent.run();
        requireLocalRepository(repo);
        if (!base.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) {
            throw new IOException("Missing or invalid base commit: " + repo.getFileName());
        }
        Git git = (allowDifference, arguments) -> {
            requireCurrent.run();
            var command = new ArrayList<>(List.of("git", "-C", repo.toString(),
                    "-c", "protocol.allow=never", "-c", "core.hooksPath=" + repo.resolve(".git/disabled-hooks")));
            command.addAll(List.of(arguments));
            var stdout = scratch.resolve("git.stdout");
            var stderr = scratch.resolve("git.stderr");
            try {
                var result = processes.execute(new ProcessExecutionRequest(caseId, command, repo,
                        Map.of("GIT_OPTIONAL_LOCKS", "0", "GIT_NO_LAZY_FETCH", "1", "GIT_NO_REPLACE_OBJECTS", "1"),
                        120, stdout, stderr, false));
                if (result.exitCode() != 0 && !(allowDifference && result.exitCode() == 1)) {
                    throw new IOException("Local Git evidence command failed: " + repo.getFileName());
                }
                return result.stdout();
            } finally {
                Files.deleteIfExists(stdout);
                Files.deleteIfExists(stderr);
            }
        };
        if (!repo.toString().equals(git.run(false, "rev-parse", "--show-toplevel").strip())) {
            throw new IOException("Benchmark Git worktree is redirected: " + repo.getFileName());
        }
        git.run(false, "cat-file", "-e", base + "^{commit}");
        String head = git.run(false, "rev-parse", "--verify", "HEAD^{commit}").strip();
        return new RepositoryEvidence(head, patch(repo, base, true, git));
    }

    static void verifyLiveRepositories(ProcessExecutionPort processes, UUID caseId, Path scratch,
            Path sourceRoot, Path candidateRoot, JsonNode aliasesManifest, Runnable requireCurrent) throws IOException {
        var aliases = new ArrayList<String>();
        aliasesManifest.fieldNames().forEachRemaining(aliases::add);
        for (String alias : BenchmarkBasketService.normalizeAliases(aliases)) {
            var aliasManifest = aliasesManifest.path(alias);
            String base = aliasManifest.path("base_sha").asText("");
            var source = collectRepository(processes, caseId, scratch, sourceRoot.resolve(alias), base, requireCurrent);
            var candidate = collectRepository(processes, caseId, scratch, candidateRoot.resolve(alias), base, requireCurrent);
            verifyLiveRepository(alias, source, aliasManifest.path("source_head_sha").asText(),
                    aliasManifest.path("base_patch_sha256").asText());
            verifyLiveRepository(alias, candidate, aliasManifest.path("candidate_head_sha").asText(),
                    aliasManifest.path("challenger_patch_sha256").asText());
        }
    }

    private static void verifyLiveRepository(String alias, RepositoryEvidence live, String head, String checksum)
            throws IOException {
        String patchHash = HexFormat.of().formatHex(digest().digest(live.patch().getBytes(StandardCharsets.UTF_8)));
        if (!live.head().equals(head) || !patchHash.equals(checksum)) {
            throw new IOException("Live benchmark repository differs from frozen evidence: " + alias);
        }
    }

    private static String git(Path repository, String... arguments) throws IOException {
        List<String> command = new ArrayList<>();
        command.add("git"); command.add("-C"); command.add(repository.toString());
        command.addAll(List.of(arguments));
        return command(command, false);
    }

    private static String command(List<String> command, boolean allowDifference) throws IOException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            byte[] bytes = process.getInputStream().readAllBytes();
            if (!process.waitFor(2, TimeUnit.MINUTES)) { process.destroyForcibly(); throw new IOException("Git patch timed out"); }
            if (process.exitValue() != 0 && !(allowDifference && process.exitValue() == 1)) {
                throw new IOException("Git patch failed: " + new String(bytes, StandardCharsets.UTF_8));
            }
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt(); throw new IOException("Git patch interrupted", ex);
        }
    }

    private static String hashTree(Path root) throws IOException {
        return hashTree(root, false);
    }

    static String hashTree(Path root, boolean rejectSymlinks) throws IOException {
        if (rejectSymlinks) requireRealDirectory(root);
        MessageDigest digest = digest();
        try (var files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.comparing(Path::toString)).toList()) {
                if (rejectSymlinks && Files.isSymbolicLink(file)) {
                    throw new IOException("Benchmark runtime contains a symbolic link: " + file.getFileName());
                }
                if (!Files.isRegularFile(file)) continue;
                digest.update(root.relativize(file).toString().getBytes(StandardCharsets.UTF_8));
                digest.update(hash(file).getBytes(StandardCharsets.US_ASCII));
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String hash(Path file) throws IOException {
        MessageDigest digest = digest();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = input.read(buffer)) >= 0) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var files = Files.walk(root)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
