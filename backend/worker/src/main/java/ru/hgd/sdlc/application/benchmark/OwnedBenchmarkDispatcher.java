package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository.Claim;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkDispatchRepository.PendingCase;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.CatalogExecutionSnapshots;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.OwnedRunDispatcher;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunCreationPreparationService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceManifest;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkDispatcher {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkDispatcher.class);
    private static final String INVALID_CONFIGURATION = "Stored benchmark configuration is invalid";

    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final OwnedBenchmarkDispatchRepository dispatch;
    private final BenchmarkWorkDispatcher workDispatcher;
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository repositories;
    private final RunCreationPreparationService runCreationPreparation;
    private final OwnedBenchmarkCheckout checkout;
    private final RunWorkspaceBootstrap workspace;
    private final ObjectMapper json;

    @Autowired
    private CatalogExecutionSnapshots catalogSnapshots;

    private record FrozenConfig(List<String> aliases, Map<String, Object> env,
                                Map<String, String> gateBindings, String runModel) {}

    public void tick() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        var owner = local.identity();
        for (var linked : dispatch.active(owner.workerId())) {
            WorkerSchedulerFence.nextItem();
            dispatch.syncCandidate(linked, owner);
        }
        for (var item : dispatch.pending(owner.workerId())) {
            WorkerSchedulerFence.nextItem();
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
        } catch (ProjectArchivedException archived) {
            dispatch.cancelUnstartedCasesForArchivedProject(item.benchmarkRunId(), item.projectId(), local.identity());
        } catch (RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException paused) {
            log.debug("Benchmark candidate preparation deferred for case {}", item.id());
        } catch (IOException | RuntimeException failure) {
            if (item.candidateRunId() == null
                    && NestedExceptionUtils.getMostSpecificCause(failure) instanceof SQLException sql
                    && "42501".equals(sql.getSQLState())) {
                log.warn("Benchmark candidate preparation denied for case {} (SQLSTATE {})", item.id(), sql.getSQLState());
                dispatch.failUnstartedPreparation(item, local.identity(),
                        "The worker database role lacks permission to prepare this benchmark candidate");
                return;
            }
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
        var owner = local.identity();
        var config = readFrozenConfig(item.configJson());
        if (config == null && item.candidateRunId() == null) {
            dispatch.failUnstartedPreparation(item, owner, INVALID_CONFIGURATION);
            return;
        }
        CatalogExecutionSnapshots.Snapshot snapshot = item.candidateRunId() != null ? null
                : item.catalogSnapshotJson() != null ? json.readValue(item.catalogSnapshotJson(), CatalogExecutionSnapshots.Snapshot.class)
                : catalogSnapshots != null ? catalogSnapshots.ensureBenchmarkSnapshot(item.benchmarkRunId()) : null;
        try (var creation = item.candidateRunId() == null
                ? snapshot == null ? runCreationPreparation.prepareBenchmarkRun(command(item, source, config), owner)
                        : runCreationPreparation.prepareBenchmarkRun(command(item, source, config), owner, snapshot)
                : null) {
            var claim = dispatch.claim(item, owner, creation);
            if (claim.isPresent()) {
                prepareClaim(local, claim.orElseThrow(), source, item.manifestJson(), config);
            }
        }
    }

    private FrozenConfig readFrozenConfig(String value) {
        try {
            var config = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(value);
            if (config == null || !config.path("repository_aliases").isArray()) {
                return null;
            }
            var aliases = json.<List<String>>convertValue(config.path("repository_aliases"),
                    json.getTypeFactory().constructCollectionType(List.class, String.class));
            if (aliases.isEmpty() || aliases.stream().anyMatch(alias -> alias == null || alias.isBlank())) {
                return null;
            }
            var envNode = config.path("env");
            Map<String, Object> env = envNode.isObject()
                    ? json.convertValue(envNode, json.getTypeFactory().constructMapType(Map.class, String.class, Object.class))
                    : Map.of();
            var bindingsNode = config.path("external_gate_bindings");
            Map<String, String> bindings = bindingsNode.isObject()
                    ? json.convertValue(bindingsNode, json.getTypeFactory().constructMapType(Map.class, String.class, String.class))
                    : Map.of();
            return new FrozenConfig(aliases, env, bindings, config.path("run_model").asText(null));
        } catch (JsonProcessingException | IllegalArgumentException malformed) {
            return null;
        }
    }

    private void prepareClaim(WorkerRegistrationSession local, Claim claim, RunEntity source,
            String manifestJson, FrozenConfig config) {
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
            if (config == null) {
                dispatch.failPreparation(claim, work, INVALID_CONFIGURATION);
                return;
            }
            RunWorkspaceManifest manifest;
            try {
                var baseShas = checkout.prepare(owner, source, candidate, manifestJson, config.aliases(), requireClaim);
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

    private CreateRunCommand command(PendingCase item, RunEntity source, FrozenConfig config) throws IOException {
        String flowAlias = BenchmarkSourceAccess.flowRepositoryAlias(json, source, config.aliases());
        var branches = repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(source.getId()).stream()
                .collect(Collectors.toMap(RunRepositoryEntity::getAlias, RunRepositoryEntity::getTargetBranch));
        return new CreateRunCommand(item.projectId(), source.getTargetBranch(), item.challengerFlow(),
                item.featureRequest(), RunLaunchSource.BENCHMARK.apiValue(), "isolated_attempt_sessions",
                "local", "require_all_gates", "benchmark/" + item.id(), config.env(), List.of(), false, null, null,
                config.aliases(), Map.of(), flowAlias, branches, config.runModel(), false, List.of(),
                List.of(), config.gateBindings());
    }
}
