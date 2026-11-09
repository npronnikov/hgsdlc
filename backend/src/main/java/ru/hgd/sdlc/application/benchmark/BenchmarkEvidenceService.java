package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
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

    private record Case(UUID id, UUID benchmarkRunId, int ordinal, UUID sourceId, UUID candidateId,
                        String manifestJson, String aliasesJson) {}

    @Scheduled(fixedDelayString = "${benchmark.evidence-interval-ms:10000}",
            initialDelayString = "${benchmark.evidence-initial-delay-ms:18000}")
    public void collectPending() {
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
                jdbc.update("UPDATE benchmark_run_cases SET status='EVIDENCE_FAILED', error_code='EVIDENCE_FAILED', error_message=?, dispatch_lease_until=NULL WHERE id=? AND dispatch_token=?",
                        ex.getMessage() == null ? "Evidence collection failed" : ex.getMessage(), item.id(), token);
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
        if (!"HEALTHY".equals(health.status()) || !item.manifestJson().equals(json.writeValueAsString(health.manifest()))) {
            throw new IOException("Source Run health changed: " + health.reason());
        }
        Path sourceRoot = paths.resolveRunWorkspaceRoot(source);
        Path candidateRoot = paths.resolveRunWorkspaceRoot(candidate);
        if (!Files.isDirectory(candidateRoot.resolve(".hgsdlc"))) throw new IOException("Candidate .hgsdlc is missing");
        Path finalRoot = Path.of(settings.getWorkspaceRoot()).toAbsolutePath().normalize()
                .resolve("benchmark-evidence").resolve(item.benchmarkRunId().toString()).resolve("case-" + item.ordinal());
        if (!Files.exists(finalRoot)) {
            Files.createDirectories(finalRoot.getParent());
            Path temp = finalRoot.getParent().resolve(".case-" + item.ordinal() + "-" + UUID.randomUUID());
            Files.createDirectories(temp);
            try {
                copyTree(sourceRoot, temp.resolve("base"));
                copyTree(candidateRoot, temp.resolve("challenger"));
                Path judge = temp.resolve("judge");
                Files.createDirectories(judge.resolve("patches"));
                JsonNode sourceManifest = json.readTree(item.manifestJson());
                Map<String, Object> aliasManifest = new LinkedHashMap<>();
                for (String alias : aliases) {
                    String base = sourceManifest.path("repositories").path(alias).path("base_sha").asText(null);
                    if (base == null) throw new IOException("B[" + alias + "] is missing");
                    Path sourceRepo = temp.resolve("base").resolve(alias);
                    Path candidateRepo = temp.resolve("challenger").resolve(alias);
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
                manifest.put("source_run_uuid", source.getId().toString());
                manifest.put("candidate_run_uuid", candidate.getId().toString());
                manifest.put("source_runtime_sha256", hashTree(temp.resolve("base/.hgsdlc")));
                manifest.put("candidate_runtime_sha256", hashTree(temp.resolve("challenger/.hgsdlc")));
                manifest.put("aliases", aliasManifest);
                manifest.put("process_metrics_sha256", hash(judge.resolve("process-metrics.json")));
                Files.writeString(judge.resolve("evidence-manifest.json"), json.writeValueAsString(manifest), StandardCharsets.UTF_8);
                makeReadOnly(temp.resolve("base"));
                makeReadOnly(temp.resolve("challenger"));
                Files.move(temp, finalRoot, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ex) {
                deleteTree(temp);
                throw ex;
            }
        }
        Path manifestFile = finalRoot.resolve("judge/evidence-manifest.json");
        if (!Files.isRegularFile(manifestFile)) throw new IOException("Frozen evidence manifest is missing");
        String manifestJson = Files.readString(manifestFile);
        Integer evidenceCount = jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_case_evidence WHERE run_case_id=?", Integer.class, item.id());
        if (evidenceCount == null || evidenceCount == 0) {
            jdbc.update("INSERT INTO benchmark_case_evidence(id, run_case_id, root_path, manifest_json, manifest_sha256, created_at) VALUES(?,?,?,?,?,?)",
                    UUID.randomUUID(), item.id(), finalRoot.toString(), manifestJson, hash(manifestFile), Timestamp.from(Instant.now()));
        }
        Integer metricsCount = jdbc.queryForObject("SELECT COUNT(*) FROM benchmark_process_metrics WHERE run_case_id=?", Integer.class, item.id());
        if (metricsCount == null || metricsCount == 0) {
            jdbc.update("INSERT INTO benchmark_process_metrics(id, run_case_id, metrics_json, computed_at) VALUES(?,?,?,?)",
                    UUID.randomUUID(), item.id(), Files.readString(finalRoot.resolve("judge/process-metrics.json")), Timestamp.from(Instant.now()));
        }
        jdbc.update("UPDATE benchmark_run_cases SET status='JUDGING', judge_status='PENDING', dispatch_lease_until=NULL WHERE id=? AND dispatch_token=?",
                item.id(), token);
    }

    private Map<String, Object> metrics(UUID source, UUID candidate) {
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

    private static void copyTree(Path source, Path target) throws IOException {
        if (!Files.isDirectory(source)) throw new IOException("Workspace is missing: " + source);
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(file)) {
                    Path link = Files.readSymbolicLink(file);
                    Path resolved = file.getParent().resolve(link).normalize();
                    if (link.isAbsolute() || !resolved.startsWith(source)) throw new IOException("External workspace symlink: " + file);
                    Files.createSymbolicLink(target.resolve(source.relativize(file)), link);
                } else {
                    Files.copy(file, target.resolve(source.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static String patch(Path repository, String base) throws IOException {
        StringBuilder output = new StringBuilder();
        output.append("# tracked and staged relative to ").append(base).append('\n');
        output.append(git(repository, "diff", "--binary", base, "--", ".", ":(exclude).hgsdlc/**"));
        output.append("\n# untracked project files\n");
        String names = git(repository, "ls-files", "--others", "--exclude-standard", "-z");
        for (String name : names.split("\u0000")) {
            if (name.isBlank() || name.equals(".hgsdlc") || name.startsWith(".hgsdlc/")) continue;
            output.append(gitDiffNewFile(repository, name));
        }
        return output.toString();
    }

    private static String gitDiffNewFile(Path repository, String name) throws IOException {
        Path file = repository.resolve(name).normalize();
        if (!file.startsWith(repository)) throw new IOException("Untracked file escapes repository");
        return command(List.of("git", "-C", repository.toString(), "diff", "--no-index", "--binary",
                "--", "/dev/null", file.toString()), true);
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
        MessageDigest digest = digest();
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).sorted(Comparator.comparing(Path::toString)).toList()) {
                digest.update(root.relativize(file).toString().getBytes(StandardCharsets.UTF_8));
                digest.update(hash(file).getBytes(StandardCharsets.US_ASCII));
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String hash(Path file) throws IOException {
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

    private static void makeReadOnly(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                if (Files.isSymbolicLink(path)) continue;
                path.toFile().setWritable(false, false);
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var files = Files.walk(root)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
}
