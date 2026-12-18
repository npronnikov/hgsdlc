package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Attempt;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Claim;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.application.execution.port.in.RunOwnerQueries;
import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Owner-local workspace and ACP operations for the Final Judge. */
@RequiredArgsConstructor
public class WorkerBenchmarkJudgeOperations implements BenchmarkJudgeOperations {
    private final WorkerRegistrationQueries registry;
    private final BenchmarkJudgeExecution judge;
    private final ProcessExecutionPort processes;
    private final BenchmarkSourceRuns runs;
    private final RunOwnerQueries queue;
    private final RunWorkspacePaths paths;
    private final ObjectMapper json;

    @Override
    public BenchmarkJudgeResult execute(Claim claim, Attempt attempt, Verified verified, Runnable requireCurrent) {
        var inputs = BenchmarkJudgeWorkspace.prepareOwned(verified.judgeRoot(), verified.sourceRoot(), verified.candidateRoot());
        return judge.execute(claim.config(), claim.featureRequest(), verified.candidate(), claim.caseId(),
                attempt.number(), verified.judgeRoot(), inputs, requireCurrent);
    }

    @Override
    public Verified verifyEvidence(Claim claim, Runnable requireCurrent) throws IOException {
        var worker = registry.findByWorkerId(claim.owner().workerId()).filter(entry -> entry.state() == State.READY
                && entry.registration().identity().equals(claim.owner())).map(Entry::registration)
                .orElseThrow(() -> new RunWorkerUnavailableException("The benchmark Judge owner is unavailable"));
        var source = requireRun(claim.sourceId(), claim);
        var candidate = requireRun(claim.candidateId(), claim);
        Path sourceRoot = workspaceRoot(source, worker.workspaceRoot());
        Path candidateRoot = workspaceRoot(candidate, worker.workspaceRoot());
        if (sourceRoot.equals(candidateRoot)) {
            throw new IOException("Judge evidence must name two distinct Run workspaces");
        }
        Path judgeRoot = BenchmarkJudgeWorkspace.caseRoot(worker.workspaceRoot(), claim.benchmarkId(), claim.ordinal(),
                claim.evidence().root()).resolve("judge");
        requireCurrent.run();
        BenchmarkJudgeWorkspace.requireDirectory(judgeRoot);
        BenchmarkJudgeWorkspace.requireDirectory(sourceRoot);
        BenchmarkJudgeWorkspace.requireDirectory(candidateRoot);
        Path manifestFile = judgeRoot.resolve("evidence-manifest.json");
        BenchmarkJudgeWorkspace.requireFile(manifestFile);
        var savedManifest = Files.readString(manifestFile);
        if (!Objects.equals(claim.evidence().manifest(), savedManifest)
                || !Objects.equals(claim.evidence().hash(), BenchmarkJudgeExecution.hash(savedManifest))) {
            throw new IOException("Frozen evidence manifest differs from the saved evidence");
        }
        JsonNode manifest = json.readTree(savedManifest);
        if (manifest == null || !"RUN_WORKSPACES".equals(manifest.path("storage_mode").asText())
                || !source.id().toString().equals(manifest.path("source_run_uuid").asText())
                || !candidate.id().toString().equals(manifest.path("candidate_run_uuid").asText())
                || !sourceRoot.toString().equals(manifest.path("source_workspace").asText())
                || !candidateRoot.toString().equals(manifest.path("candidate_workspace").asText())) {
            throw new IOException("Frozen evidence does not match the case Run workspaces");
        }
        verifyFiles(claim, judgeRoot, sourceRoot, candidateRoot, manifest, requireCurrent);
        requireCurrent.run();
        return new Verified(judgeRoot, sourceRoot, candidateRoot, candidate);
    }

    private void verifyFiles(Claim claim, Path judgeRoot, Path sourceRoot, Path candidateRoot,
                             JsonNode manifest, Runnable requireCurrent) throws IOException {
        var aliases = BenchmarkSourceAccess.normalizeAliases(json.convertValue(json.readTree(claim.runConfig())
                .path("repository_aliases"), json.getTypeFactory().constructCollectionType(List.class, String.class)));
        var aliasesManifest = manifest.path("aliases");
        var actualAliases = new HashSet<String>();
        aliasesManifest.fieldNames().forEachRemaining(actualAliases::add);
        if (aliases.isEmpty() || !actualAliases.equals(new HashSet<>(aliases))) {
            throw new IOException("Frozen Judge evidence repository aliases differ from the case");
        }
        var sourceManifest = json.readTree(claim.sourceManifest()).path("repositories");
        requireHash(judgeRoot.resolve("process-metrics.json"), manifest.path("process_metrics_sha256").asText());
        var patches = judgeRoot.resolve("patches");
        BenchmarkJudgeWorkspace.requireDirectory(patches);
        for (String alias : aliases) {
            requireCurrent.run();
            JsonNode repository = aliasesManifest.path(alias);
            String base = sourceManifest.path(alias).path("base_sha").asText();
            if (!base.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}") || !base.equals(repository.path("base_sha").asText())) {
                throw new IOException("Frozen Judge evidence base differs for alias " + alias);
            }
            requireHash(patches.resolve(alias + "-base.patch"), repository.path("base_patch_sha256").asText());
            requireHash(patches.resolve(alias + "-challenger.patch"), repository.path("challenger_patch_sha256").asText());
        }
        for (String role : List.of("source", "candidate")) {
            requireCurrent.run();
            Path runtime = (role.equals("source") ? sourceRoot : candidateRoot).resolve(".hgsdlc");
            BenchmarkJudgeWorkspace.requireDirectory(runtime);
            if (!BenchmarkEvidenceFiles.hashTree(runtime, true).equals(manifest.path(role + "_runtime_sha256").asText())) {
                throw new IOException("Frozen Judge evidence runtime differs for " + role);
            }
        }
        Path scratch = Files.createTempDirectory(judgeRoot, ".verify-");
        try {
            BenchmarkEvidenceFiles.verifyLiveRepositories(processes, claim.caseId(), scratch, sourceRoot,
                    candidateRoot, aliasesManifest, requireCurrent);
        } finally {
            Files.deleteIfExists(scratch);
        }
    }

    private static void requireHash(Path file, String hash) throws IOException {
        BenchmarkJudgeWorkspace.requireFile(file);
        BenchmarkEvidenceFiles.requireChecksum(file, hash);
    }

    private Source requireRun(UUID id, Claim claim) throws IOException {
        if (id == null) {
            throw new IOException("Source or candidate Run was explicitly purged");
        }
        var run = runs.find(id).orElseThrow(() -> new IOException("Judge input Run is unavailable"));
        if (!Objects.equals(claim.projectId(), run.projectId()) || queue.findOwner(id).filter(claim.owner().workerId()::equals).isEmpty()
                || run.status() != ru.hgd.sdlc.domain.execution.RunStatus.COMPLETED || run.clearedAt() != null) {
            throw new IOException("Judge input Run is unavailable on the case owner");
        }
        return run;
    }

    private Path workspaceRoot(Source run, String ownerRoot) throws IOException {
        Path expected = paths.resolveRunWorkspaceRoot(ownerRoot, run.id());
        if (!expected.toString().equals(run.workspaceRoot())) {
            throw new IOException("Judge input Run workspace does not match the registered worker");
        }
        return expected;
    }

}
