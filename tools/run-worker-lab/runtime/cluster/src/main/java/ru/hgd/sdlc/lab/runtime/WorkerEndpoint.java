package ru.hgd.sdlc.lab.runtime;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.rest.runtime.RuntimeController.GateActionResponse;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;

@RestController
public class WorkerEndpoint {
    private final WorkerRegistryService registry;
    private final ClusterSettingsService clusterSettings;
    private final BenchmarkOwnerAccess benchmarkOwners;
    private final ru.hgd.sdlc.application.benchmark.BenchmarkBasketService benchmarkBaskets;
    private final RunWorkerApplicationService workers;
    private final ClusterGateService gates;
    private final WorkerTestControls controls;
    private final AuthorizationService authorization;
    private final LabDataReset reset;
    private final ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService cleanup;
    private final ru.hgd.sdlc.application.execution.service.RunPrStateService mergePoll;
    private final byte[] secret;

    public WorkerEndpoint(WorkerRegistryService registry, ClusterSettingsService clusterSettings,
                          BenchmarkOwnerAccess benchmarkOwners, ru.hgd.sdlc.application.benchmark.BenchmarkBasketService benchmarkBaskets,
                          RunWorkerApplicationService workers, ClusterGateService gates,
                          WorkerTestControls controls, AuthorizationService authorization, LabDataReset reset,
                          ru.hgd.sdlc.application.execution.service.RunWorkspaceCleanupService cleanup,
                          ru.hgd.sdlc.application.execution.service.RunPrStateService mergePoll,
                          @Value("${lab.worker.secret}") String secret) {
        this.registry = registry;
        this.clusterSettings = clusterSettings;
        this.benchmarkOwners = benchmarkOwners;
        this.benchmarkBaskets = benchmarkBaskets;
        this.workers = workers;
        this.gates = gates;
        this.controls = controls;
        this.authorization = authorization;
        this.reset = reset;
        this.cleanup = cleanup;
        this.mergePoll = mergePoll;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/api/worker")
    Map<String, Object> status() {
        return Map.of("worker_id", registry.workerId(), "incarnation", registry.incarnation(), "ready", registry.isReady());
    }

    @PostMapping("/api/lab/internal/wake/{runId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void wake(@PathVariable UUID runId, @RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        workers.localWake(runId);
    }

    public record SettingsRevision(long revision) {}
    public record BenchmarkHealth(UUID sourceRunId, java.util.List<String> aliases) {}

    @PostMapping("/api/lab/internal/benchmark/health")
    Object benchmarkHealth(@RequestBody BenchmarkHealth request,
                           @RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        if (!benchmarkOwners.ownsSource(request.sourceRunId())) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Not the live baseline owner");
        }
        return benchmarkBaskets.health(request.sourceRunId(), request.aliases());
    }

    @PostMapping("/api/lab/internal/settings/apply")
    Map<String, Object> applySettings(@RequestBody SettingsRevision revision,
                                    @RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        clusterSettings.notified(revision.revision());
        return clusterSettings.status();
    }

    @GetMapping("/api/lab/internal/settings/state")
    Map<String, Object> settingsState(@RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        return clusterSettings.status();
    }

    @PostMapping("/api/lab/internal/reset")
    Map<String, Integer> reset(@RequestHeader("X-Lab-Worker-Secret") String presented) throws InterruptedException {
        requireSecret(presented);
        return Map.of("deleted_runs", reset.clear());
    }

    @PostMapping("/api/lab/internal/workspace-cleanup")
    Object cleanup(@RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        // Exposed only for deterministic tests; scheduled jobs use this same production service.
        controls.requireEnabled();
        return cleanup.cleanupWorkspaces(new ru.hgd.sdlc.application.execution.command.CleanupWorkspacesCommand("lab-test"));
    }

    @PostMapping("/api/runs/{runId}/wake")
    @ResponseStatus(HttpStatus.ACCEPTED)
    void wake(@PathVariable UUID runId, @AuthenticationPrincipal User actor) {
        authorization.requireRunOperate(runId, actor);
        workers.wake(runId);
    }

    @PostMapping("/api/lab/internal/merge-poll")
    Map<String, String> pollMerge(@RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        controls.requireEnabled();
        mergePoll.pollAwaitingMergeRuns();
        return Map.of("worker_id", registry.workerId());
    }

    @PostMapping("/api/gates/{gateId}/answer")
    @ResponseStatus(HttpStatus.ACCEPTED)
    GateActionResponse answer(@PathVariable UUID gateId, @RequestHeader("Idempotency-Key") UUID key,
                              @RequestBody ClusterGateService.Answer answer, @AuthenticationPrincipal User actor) {
        return gates.accept(gateId, key, ClusterGateService.Action.ANSWER, answer.expectedVersion(), answer, actor);
    }

    @PostMapping("/api/lab/internal/barriers/{point}")
    Map<String, Object> arm(@PathVariable WorkerTestControls.Point point, @RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        controls.arm(point);
        return controls.status(point);
    }

    @GetMapping("/api/lab/internal/barriers/{point}")
    Map<String, Object> barrier(@PathVariable WorkerTestControls.Point point, @RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        return controls.status(point);
    }

    @DeleteMapping("/api/lab/internal/barriers/{point}")
    Map<String, Object> release(@PathVariable WorkerTestControls.Point point, @RequestHeader("X-Lab-Worker-Secret") String presented) {
        requireSecret(presented);
        controls.release(point);
        return controls.status(point);
    }

    private void requireSecret(String presented) {
        if (!MessageDigest.isEqual(secret, presented.getBytes(StandardCharsets.UTF_8))) throw new ForbiddenException("Worker authentication failed");
    }
}
