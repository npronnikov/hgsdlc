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
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository.Claim;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository.PendingCase;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunLifecycleService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkDispatcher {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkDispatcher.class);

    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final OwnedBenchmarkDispatchRepository dispatch;
    private final BenchmarkWorkDispatcher workDispatcher;
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository repositories;
    private final RunLifecycleService runLifecycle;
    private final OwnedBenchmarkCheckout checkout;
    private final RunWorkspaceBootstrap workspace;
    private final ObjectMapper json;

    @Scheduled(fixedDelayString = "${benchmark.dispatch-interval-ms:5000}",
            initialDelayString = "${benchmark.dispatch-initial-delay-ms:15000}")
    public void tick() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        var owner = local.identity();
        for (var linked : dispatch.active(owner.workerId())) {
            dispatch.syncCandidate(linked, owner);
        }
        for (var item : dispatch.pending(owner.workerId())) {
            if (!local.acceptsWork()) {
                return;
            }
            workDispatcher.submit(item.id(), false, () -> prepareIfReady(local, item));
        }
    }

    private void prepareIfReady(WorkerRegistrationSession local, PendingCase item) {
        if (!local.acceptsWork()) {
            return;
        }
        try {
            prepare(local, item);
        } catch (RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException paused) {
            log.debug("Benchmark candidate preparation deferred for case {}", item.id());
        } catch (IOException | RuntimeException failure) {
            log.warn("Benchmark candidate preparation failed for case {} ({})", item.id(),
                    failure.getClass().getSimpleName());
        }
    }

    private void prepare(WorkerRegistrationSession local, PendingCase item) throws IOException {
        if (item.sourceRunId() == null) {
            dispatch.failMissingSource(item, local.identity());
            return;
        }
        RunEntity source = runs.findById(item.sourceRunId()).orElse(null);
        if (source == null) {
            return;
        }
        var config = json.readTree(item.configJson());
        var aliases = json.<List<String>>convertValue(config.path("repository_aliases"),
                json.getTypeFactory().constructCollectionType(List.class, String.class));
        var owner = local.identity();
        try (var creation = item.candidateRunId() == null
                ? runLifecycle.prepareBenchmarkRun(command(item, source, config, aliases), owner) : null) {
            var claim = dispatch.claim(item, owner, creation);
            if (claim.isPresent()) {
                prepareClaim(local, claim.orElseThrow(), source, item.manifestJson(), aliases);
            }
        }
    }

    private void prepareClaim(WorkerRegistrationSession local, Claim claim, RunEntity source,
            String manifestJson, List<String> aliases) {
        var candidate = runs.findById(claim.candidateRunId()).orElse(null);
        if (candidate == null || candidate.getStatus() != RunStatus.CREATED) {
            return;
        }
        var owner = claim.owner();
        var work = new RunWork(candidate.getId(), owner.workerId(), owner.incarnationId(), candidate.getResourceVersion(),
                candidate.getCurrentNodeId(), null);
        Runnable requireClaim = () -> {
            if (!local.acceptsWork() || !dispatch.isCurrent(claim, work)) {
                throw new RunWorkerUnavailableException("The benchmark preparation claim is no longer current");
            }
        };

        boolean ready;
        try (var writer = activities.getObject().enterWriter(candidate.getId())) {
            requireClaim.run();
            RunWorkspaceManifest manifest;
            try {
                var baseShas = checkout.prepare(owner, source, candidate, manifestJson, aliases, requireClaim);
                requireClaim.run();
                manifest = workspace.completeBenchmarkWorkspace(work, candidate, baseShas);
            } catch (IOException | NodeFailureException | ValidationException failure) {
                dispatch.failPreparation(claim, work,
                        failure.getMessage() == null ? "Candidate preparation failed" : failure.getMessage());
                return;
            }
            requireClaim.run();
            ready = dispatch.ready(claim, work, manifest);
        }
        if (ready) {
            dispatcher.ifAvailable(ownerDispatcher -> ownerDispatcher.wake(owner, candidate.getId()));
        }
    }

    private CreateRunCommand command(PendingCase item, RunEntity source, JsonNode config, List<String> aliases)
            throws IOException {
        String flowAlias = BenchmarkDispatcher.flowRepositoryAlias(json, source, aliases);
        var branches = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(source.getId()).stream()
                .collect(Collectors.toMap(RunRepositoryEntity::getAlias, RunRepositoryEntity::getTargetBranch));
        Map<String, Object> env = config.path("env").isObject()
                ? json.convertValue(config.path("env"),
                        json.getTypeFactory().constructMapType(Map.class, String.class, Object.class)) : Map.of();
        Map<String, String> bindings = config.path("external_gate_bindings").isObject()
                ? json.convertValue(config.path("external_gate_bindings"),
                        json.getTypeFactory().constructMapType(Map.class, String.class, String.class)) : Map.of();
        return new CreateRunCommand(item.projectId(), source.getTargetBranch(), item.challengerFlow(),
                item.featureRequest(), RunLaunchSource.BENCHMARK.apiValue(), "isolated_attempt_sessions",
                "local", "require_all_gates", "benchmark/" + item.id(), env, List.of(), false, null, null,
                aliases, Map.of(), flowAlias, branches, config.path("run_model").asText(null), false, List.of(),
                List.of(), bindings);
    }
}
