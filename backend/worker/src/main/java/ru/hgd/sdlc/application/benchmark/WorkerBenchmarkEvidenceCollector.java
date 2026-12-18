package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.Case;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.Claim;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.SavedEvidence;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.CollectedEvidence;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Repository;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceFiles.collectRepository;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceFiles.hash;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceFiles.hashTree;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceFiles.requireChecksum;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceFiles.requireLocalRepository;
import static ru.hgd.sdlc.application.benchmark.BenchmarkEvidenceFiles.requireRealDirectory;

/** Materializes owner-local evidence, retaining both Run writer permits until publication. */
@RequiredArgsConstructor
public class WorkerBenchmarkEvidenceCollector implements BenchmarkEvidenceCollector {
    private final OwnedBenchmarkEvidenceRepository evidence;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final WorkerRegistrationQueries registry;
    private final BenchmarkSourceWorkspace sourceWorkspace;
    private final BenchmarkSourceRuns runs;
    private final BenchmarkLocalSourceReader sourceReader;
    private final ProcessExecutionPort processes;
    private final ObjectMapper json;

    private record FrozenEvidence(Path root, String manifest, String hash, String metrics) {}

    @Override
    public void collect(Claim claim, Runnable requireCurrent) throws IOException {
        Case item = claim.item();
        requireCurrent.run();
        if (item.sourceId() == null || item.candidateId() == null) {
            throw new IOException("Source or candidate Run was explicitly purged");
        }
        Source source = requireCompletedRun(item.sourceId(), item.projectId());
        Source candidate = requireCompletedRun(item.candidateId(), item.projectId());
        if (source.id().equals(candidate.id()) || candidate.launchSource() != RunLaunchSource.BENCHMARK
                || !candidate.benchmarkProtected()) {
            throw new IOException("Invalid candidate Run for evidence collection");
        }

        try (var sourceWriter = activities.getObject().enterWriter(source.id());
                var candidateWriter = activities.getObject().enterWriter(candidate.id())) {
            var owner = claim.owner();
            Path workspace = registry.findByWorkerId(owner.workerId())
                    .filter(row -> row.state() == State.READY && row.registration().identity().equals(owner))
                    .map(row -> Path.of(row.registration().workspaceRoot()).toAbsolutePath().normalize())
                    .orElseThrow(() -> new RunWorkerUnavailableException("The benchmark evidence worker is unavailable"));
            requireCurrent.run();
            Path sourceRoot = sourceWorkspace.workspace(source, owner);
            Path candidateRoot = sourceWorkspace.workspace(candidate, owner);
            if (!sourceRoot.toString().equals(source.workspaceRoot())
                    || !candidateRoot.toString().equals(candidate.workspaceRoot())) {
                throw new IOException("Benchmark Run workspace does not match the registered worker");
            }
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
            var health = sourceReader.inspect(source, aliases, owner);
            String changeReason = BenchmarkSourceAccess.manifestChangeReason(json, item.manifestJson(), health);
            if (changeReason != null) {
                throw new IOException("Source Run health changed: " + changeReason);
            }

            requireCurrent.run();
            Path parent = createCanonicalDirectory(createCanonicalDirectory(workspace.resolve("benchmark-evidence"))
                    .resolve(item.benchmarkRunId().toString()));
            Path root = parent.resolve("case-" + item.ordinal());
            SavedEvidence saved = evidence.savedEvidence(item.id());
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
            evidence.publish(claim, new CollectedEvidence(frozen.root().toString(), frozen.manifest(), frozen.hash(), frozen.metrics()), source, candidate);
        }
    }

    private Source requireCompletedRun(UUID id, UUID projectId) throws IOException {
        var run = runs.find(id).orElseThrow(() -> new IOException("Benchmark Run is unavailable"));
        if (!projectId.equals(run.projectId()) || run.status() != RunStatus.COMPLETED || run.clearedAt() != null) {
            throw new IOException("Benchmark Run is incomplete or its workspace is unavailable");
        }
        return run;
    }

    private List<String> requireAliases(Case item, Source candidate) throws IOException {
        var type = json.getTypeFactory().constructCollectionType(List.class, String.class);
        List<String> aliases = BenchmarkSourceAccess.normalizeAliases(
                json.convertValue(json.readTree(item.configJson()).path("repository_aliases"), type));
        var configured = runs.repositories(candidate.id());
        if (!configured.stream().map(Repository::alias).sorted().toList().equals(aliases)) {
            throw new IOException("Candidate Run repository aliases differ from the case");
        }
        var frozen = json.readTree(item.manifestJson()).path("repositories");
        for (var repo : configured) {
            if (!frozen.path(repo.alias()).path("base_sha").asText("").equalsIgnoreCase(repo.baseHeadSha())) {
                throw new IOException("Candidate Run base differs from the case: " + repo.alias());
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
                json.writeValueAsString(evidence.processMetrics(item.sourceId(), item.candidateId())));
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
        BenchmarkEvidenceFiles.verifyLiveRepositories(processes, item.id(), scratch, sourceRoot, candidateRoot,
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


}
