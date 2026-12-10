package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Attempt;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Claim;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Pending;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Component
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkJudge {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkJudge.class);
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final WorkerRegistryRepository registry;
    private final OwnedBenchmarkJudgeRepository claims;
    private final BenchmarkWorkDispatcher work;
    private final BenchmarkJudgeService judge;
    private final AcpProcessLifecyclePort acp;
    private final ProcessExecutionPort processes;
    private final ExecutionRunRepository runs;
    private final RunWorkerQueueRepository queue;
    private final RunWorkspacePaths paths;
    private final ObjectMapper json;

    @Scheduled(fixedDelayString = "${benchmark.judge-interval-ms:10000}",
            initialDelayString = "${benchmark.judge-initial-delay-ms:22000}")
    public void tick() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        var pending = claims.pending(local.identity().workerId());
        acp.setBenchmarkJudgePending(!pending.isEmpty());
        for (var item : pending) {
            work.submit(item.caseId(), true, () -> evaluate(local, item));
        }
    }

    private void evaluate(WorkerRegistrationSession local, Pending item) {
        if (!local.acceptsWork() || !acp.reserveBenchmarkSlot(item.caseId())) {
            return;
        }
        try (var writer = activities.getObject().enterWriter(item.caseId())) {
            evaluateClaim(local, item);
        } catch (RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException paused) {
            log.debug("Benchmark Judge deferred for case {}", item.caseId());
        } catch (RuntimeException failure) {
            log.warn("Benchmark Judge interrupted for case {}", item.caseId(), failure);
        } finally {
            acp.releaseBenchmarkSlot(item.caseId());
        }
    }

    private void evaluateClaim(WorkerRegistrationSession local, Pending item) {
        var claim = claims.claim(item, local.identity()).orElse(null);
        if (claim == null) {
            return;
        }
        Runnable requireCurrent = () -> {
            if (Thread.currentThread().isInterrupted() || !local.acceptsWork() || !claims.isCurrent(claim)) {
                throw new RunWorkerUnavailableException("The benchmark Judge claim is no longer current");
            }
        };
        var verified = verifyOrFail(claim, null, requireCurrent);
        if (verified == null) {
            return;
        }

        var attempt = claims.startAttempt(claim);
        requireCurrent.run();
        var inputs = BenchmarkJudgeWorkspace.prepareOwned(verified.judgeRoot(), verified.sourceRoot(), verified.candidateRoot());
        var result = judge.execute(claim.config(), claim.featureRequest(), verified.candidate(), item.caseId(),
                attempt.number(), verified.judgeRoot(), inputs, requireCurrent);
        // Keep the claim and writer permit until the supervisor confirms ACP and its children exited.
        acp.stop(item.caseId(), "Final Judge attempt finished");
        requireCurrent.run();
        // A native tool launched by the agent can bypass ACP's file API.
        if (result.valid() && verifyOrFail(claim, attempt, requireCurrent) == null) {
            return;
        }
        claims.finish(claim, attempt, result);
    }

    private Verified verifyOrFail(Claim claim, Attempt attempt, Runnable requireCurrent) {
        requireCurrent.run();
        try {
            return verifyEvidence(claim, requireCurrent);
        } catch (ProcessCancelledException cancelled) {
            throw new RunWorkerUnavailableException("The benchmark Judge evidence check was interrupted");
        } catch (IOException | IllegalArgumentException | ValidationException invalid) {
            requireCurrent.run();
            log.warn("Benchmark Judge evidence unavailable for case {}", claim.caseId(), invalid);
            claims.evidenceFailed(claim, attempt,
                    invalid.getMessage() == null ? "Frozen Judge evidence is unavailable" : invalid.getMessage());
            return null;
        }
    }

    private Verified verifyEvidence(Claim claim, Runnable requireCurrent) throws IOException {
        var worker = registry.findByWorkerId(claim.owner().workerId()).filter(entry -> entry.state() == State.READY
                && entry.registration().identity().equals(claim.owner())).map(WorkerRegistryRepository.Entry::registration)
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
                || !Objects.equals(claim.evidence().hash(), BenchmarkJudgeService.hash(savedManifest))) {
            throw new IOException("Frozen evidence manifest differs from the saved evidence");
        }
        JsonNode manifest = json.readTree(savedManifest);
        if (manifest == null || !"RUN_WORKSPACES".equals(manifest.path("storage_mode").asText())
                || !source.getId().toString().equals(manifest.path("source_run_uuid").asText())
                || !candidate.getId().toString().equals(manifest.path("candidate_run_uuid").asText())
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
        var aliases = BenchmarkBasketService.normalizeAliases(json.convertValue(json.readTree(claim.runConfig())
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
            if (!BenchmarkEvidenceService.hashTree(runtime, true).equals(manifest.path(role + "_runtime_sha256").asText())) {
                throw new IOException("Frozen Judge evidence runtime differs for " + role);
            }
        }
        Path scratch = Files.createTempDirectory(judgeRoot, ".verify-");
        try {
            BenchmarkEvidenceService.verifyLiveRepositories(processes, claim.caseId(), scratch, sourceRoot,
                    candidateRoot, aliasesManifest, requireCurrent);
        } finally {
            Files.deleteIfExists(scratch);
        }
    }

    private static void requireHash(Path file, String hash) throws IOException {
        BenchmarkJudgeWorkspace.requireFile(file);
        BenchmarkEvidenceService.requireChecksum(file, hash);
    }

    private RunEntity requireRun(UUID id, Claim claim) throws IOException {
        if (id == null) {
            throw new IOException("Source or candidate Run was explicitly purged");
        }
        var run = runs.findById(id).orElseThrow(() -> new IOException("Judge input Run is unavailable"));
        if (!Objects.equals(claim.projectId(), run.getProjectId()) || queue.findOwner(id).filter(claim.owner().workerId()::equals).isEmpty()
                || run.getStatus() != ru.hgd.sdlc.domain.execution.RunStatus.COMPLETED || run.getClearedAt() != null) {
            throw new IOException("Judge input Run is unavailable on the case owner");
        }
        return run;
    }

    private Path workspaceRoot(RunEntity run, String ownerRoot) throws IOException {
        Path expected = paths.resolveRunWorkspaceRoot(ownerRoot, run.getId());
        if (!expected.toString().equals(run.getWorkspaceRoot())) {
            throw new IOException("Judge input Run workspace does not match the registered worker");
        }
        return expected;
    }

    private record Verified(Path judgeRoot, Path sourceRoot, Path candidateRoot, RunEntity candidate) {}
}
