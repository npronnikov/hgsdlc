package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.RunPrStateView;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class RunPrStateServiceTest {

    @Test
    void fetchPrStatesReturnsLiveStatePerRepository() throws Exception {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity merged = repository(runId, "api", 7);
        RunRepositoryEntity open = repository(runId, "web", 9);
        Fixture fx = fixture(runId, List.of(merged, open));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "api", 7), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(true, true, "sha-merged"));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "web", 9), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, false, null));

        List<RunPrStateView> states = fx.service.fetchPrStates(runId);

        Assertions.assertEquals(2, states.size());
        RunPrStateView mergedView = states.get(0);
        Assertions.assertEquals("api", mergedView.alias());
        Assertions.assertEquals(Boolean.TRUE, mergedView.merged());
        Assertions.assertEquals(Boolean.TRUE, mergedView.closed());
        Assertions.assertEquals("sha-merged", mergedView.mergeCommitSha());
        Assertions.assertFalse(mergedView.unavailable());
        RunPrStateView openView = states.get(1);
        Assertions.assertEquals("web", openView.alias());
        Assertions.assertEquals(Boolean.FALSE, openView.merged());
        Assertions.assertEquals(Boolean.FALSE, openView.closed());
        Assertions.assertFalse(openView.unavailable());
    }

    @Test
    void fetchPrStatesMarksUnavailableWhenScmCallFails() throws Exception {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity repository = repository(runId, "api", 7);
        Fixture fx = fixture(runId, List.of(repository));
        Mockito.when(fx.scmPrService.fetchPrState(ArgumentMatchers.any(), ArgumentMatchers.anyString(),
                        ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenThrow(new IOException("gitverse down"));

        List<RunPrStateView> states = fx.service.fetchPrStates(runId);

        Assertions.assertEquals(1, states.size());
        Assertions.assertTrue(states.get(0).unavailable());
        Assertions.assertNull(states.get(0).merged());
        Assertions.assertNull(states.get(0).closed());
        Assertions.assertEquals("https://gitverse.com/owner/api/pulls/7", states.get(0).prUrl());
    }

    @Test
    void fetchPrStatesAllUnavailableWhenProjectHasNoScmProvider() {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity repository = repository(runId, "api", 7);
        Fixture fx = fixture(runId, List.of(repository), false);

        List<RunPrStateView> states = fx.service.fetchPrStates(runId);

        Assertions.assertEquals(1, states.size());
        Assertions.assertTrue(states.get(0).unavailable());
        Mockito.verifyNoInteractions(fx.scmPrService);
    }

    @Test
    void unavailableScmSecretReturnsUnavailableAndKeepsMergePending() {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity repository = repository(runId, "api", 7);
        Fixture fx = fixture(runId, List.of(repository));
        Mockito.when(fx.providerReader.getRequired(ArgumentMatchers.any()))
                .thenThrow(new ValidationException("SCM API token is unavailable"));

        List<RunPrStateView> states = fx.service.fetchPrStates(runId);
        Assertions.assertEquals(1, states.size());
        Assertions.assertTrue(states.getFirst().unavailable());
        fx.poll();
        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work, states);
        Mockito.verifyNoInteractions(fx.scmPrService);
    }

    @Test
    void ownerPollCompletesRunWhenAllNonSkippedPrsMerged() throws Exception {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity first = repository(runId, "api", 7);
        RunRepositoryEntity second = repository(runId, "web", 9);
        RunRepositoryEntity skipped = repository(runId, "docs", 0);
        skipped.setPrUrl(null);
        skipped.setPrStatus(ru.hgd.sdlc.domain.execution.RunPublishStatus.SKIPPED);
        Fixture fx = fixture(runId, List.of(first, skipped, second));
        Mockito.when(fx.scmPrService.fetchPrState(ArgumentMatchers.any(), ArgumentMatchers.anyString(),
                        ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenReturn(new PrState(true, true, "sha"));

        fx.poll();

        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work,
                List.of(view(first, true, true, "sha"), view(second, true, true, "sha")));
        Mockito.verifyNoMoreInteractions(fx.transitions);
    }

    @Test
    void ownerPollRejectsRunWhenAnyPrIsClosedWithoutMerge() throws Exception {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity first = repository(runId, "api", 7);
        RunRepositoryEntity second = repository(runId, "web", 9);
        Fixture fx = fixture(runId, List.of(first, second));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "api", 7), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(true, true, "sha"));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "web", 9), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, true, null));

        fx.poll();

        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work,
                List.of(view(first, true, true, "sha"), view(second, false, true, null)));
        Mockito.verifyNoMoreInteractions(fx.transitions);
    }

    @Test
    void ownerPollKeepsRunWaitingWhileAllPrsOpen() throws Exception {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity repository = repository(runId, "api", 7);
        Fixture fx = fixture(runId, List.of(repository));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "api", 7), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, false, null));

        fx.poll();

        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work, List.of(view(repository, false, false, null)));
        Mockito.verifyNoMoreInteractions(fx.transitions);
    }

    @Test
    void ownerPollDoesNotCompleteWhenStateUnavailable() {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity repository = repository(runId, "api", 7);
        Fixture fx = fixture(runId, List.of(repository), false);

        fx.poll();

        Mockito.verifyNoInteractions(fx.scmPrService);
        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work,
                List.of(new RunPrStateView(repository.getAlias(), repository.getPrUrl(), repository.getPrNumber(), null, null, null, true)));
        Mockito.verifyNoMoreInteractions(fx.transitions);
    }

    @Test
    void ownerPollRecordsAnExplicitEmptyObservationWhenAllPrsAreSkipped() {
        UUID runId = UUID.randomUUID();
        RunRepositoryEntity skipped = repository(runId, "docs", 0);
        skipped.setPrStatus(RunPublishStatus.SKIPPED);
        Fixture fx = fixture(runId, List.of(skipped));

        fx.poll();

        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work, List.of());
        Mockito.verifyNoMoreInteractions(fx.transitions);
        Mockito.verifyNoInteractions(fx.scmPrService);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void workerPollOnlyFetchesScmForItsCurrentMergeWork(boolean current) throws Exception {
        UUID runId = UUID.randomUUID();
        var repository = repository(runId, "api", 7);
        Fixture fx = fixture(runId, List.of(repository));
        var owner = fx.registration.identity();
        var work = fx.work;
        var latest = current ? work : new RunWork(runId, owner.workerId(), owner.incarnationId(), 2, work.nodeId(), work.attemptId());
        Mockito.when(fx.queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(
                new RunWorkerQueueRepository.OwnedRun(latest, RunStatus.AWAITING_MERGE)));
        var coordinates = new PrCoordinates("owner", "api", 7);
        Mockito.when(fx.scmPrService.fetchPrState(coordinates, "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(true, true, "sha"));

        fx.poll();

        if (current) {
            Mockito.verify(fx.scmPrService).fetchPrState(coordinates, "token", "gitverse", "https://api", "user");
            Mockito.verify(fx.transitions).observeOwnedMerge(work, List.of(view(repository, true, true, "sha")));
        } else {
            Mockito.verifyNoInteractions(fx.scmPrService, fx.transitions);
        }
        Mockito.verifyNoMoreInteractions(fx.transitions);
    }

    @Test
    void pollIsJournaledOnlyWhenTheObservedPullRequestStateChanges() throws Exception {
        UUID runId = UUID.randomUUID();
        var api = repository(runId, "api", 7);
        var web = repository(runId, "web", 9);
        Fixture fx = fixture(runId, List.of(api, web));
        var integrationCalls = Mockito.mock(IntegrationCallRecorder.class);
        ReflectionTestUtils.setField(fx.service, "integrationCalls", integrationCalls);
        // четыре тика опроса: открыты → смёржен один → то же → смёржен второй
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "api", 7), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, false, null), new PrState(true, true, "sha"), new PrState(true, true, "sha"),
                        new PrState(true, true, "sha"));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "web", 9), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, false, null), new PrState(false, false, null), new PrState(false, false, null),
                        new PrState(true, true, "sha-2"));

        // группа открыта с момента создания PR: первое наблюдение ничего не меняет
        fx.poll();
        Mockito.verifyNoInteractions(integrationCalls);

        // смёржен один PR группы
        fx.poll();
        Mockito.verify(integrationCalls).call(ArgumentMatchers.eq("scm"), ArgumentMatchers.eq("gitverse"),
                ArgumentMatchers.eq(runId), ArgumentMatchers.any(), ArgumentMatchers.eq(true), ArgumentMatchers.eq("ok"),
                ArgumentMatchers.isNull(),
                ArgumentMatchers.eq(Map.of("changed", List.of("api"), "pr_states", Map.of("api", "merged", "web", "open"))));

        // состояние то же — опрос не попадает в журнал
        fx.poll();
        Mockito.verify(integrationCalls, Mockito.times(1)).call(ArgumentMatchers.any(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.anyBoolean(), ArgumentMatchers.any(),
                ArgumentMatchers.any(), ArgumentMatchers.any());

        // смёржен второй PR — наблюдение передано переходу, который завершает запуск
        fx.poll();
        Mockito.verify(integrationCalls).call(ArgumentMatchers.eq("scm"), ArgumentMatchers.eq("gitverse"),
                ArgumentMatchers.eq(runId), ArgumentMatchers.any(), ArgumentMatchers.eq(true), ArgumentMatchers.eq("ok"),
                ArgumentMatchers.isNull(),
                ArgumentMatchers.eq(Map.of("changed", List.of("web"), "pr_states", Map.of("api", "merged", "web", "merged"))));
        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work,
                List.of(view(api, true, true, "sha"), view(web, true, true, "sha-2")));
    }

    @Test
    void closedPullRequestIsJournaledOnceWithTheRejection() throws Exception {
        UUID runId = UUID.randomUUID();
        var api = repository(runId, "api", 7);
        var web = repository(runId, "web", 9);
        Fixture fx = fixture(runId, List.of(api, web));
        var integrationCalls = Mockito.mock(IntegrationCallRecorder.class);
        ReflectionTestUtils.setField(fx.service, "integrationCalls", integrationCalls);
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "api", 7), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, false, null));
        Mockito.when(fx.scmPrService.fetchPrState(new PrCoordinates("owner", "web", 9), "token", "gitverse", "https://api", "user"))
                .thenReturn(new PrState(false, true, null));

        fx.poll();

        Mockito.verify(integrationCalls).call(ArgumentMatchers.eq("scm"), ArgumentMatchers.eq("gitverse"),
                ArgumentMatchers.eq(runId), ArgumentMatchers.any(), ArgumentMatchers.eq(true), ArgumentMatchers.eq("ok"),
                ArgumentMatchers.isNull(),
                ArgumentMatchers.eq(Map.of("changed", List.of("web"), "pr_states", Map.of("api", "open", "web", "closed"))));
        Mockito.verify(fx.transitions).observeOwnedMerge(fx.work,
                List.of(view(api, false, false, null), view(web, false, true, null)));
    }

    @Test
    void pollThatCouldNotReadTheStateIsNotJournaled() throws Exception {
        UUID runId = UUID.randomUUID();
        Fixture fx = fixture(runId, List.of(repository(runId, "api", 7)));
        var integrationCalls = Mockito.mock(IntegrationCallRecorder.class);
        ReflectionTestUtils.setField(fx.service, "integrationCalls", integrationCalls);
        Mockito.when(fx.scmPrService.fetchPrState(ArgumentMatchers.any(), ArgumentMatchers.anyString(),
                        ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenThrow(new IOException("gitverse down"));

        fx.poll();

        Mockito.verifyNoInteractions(integrationCalls);
    }

    private record Fixture(
            RunPrStateService service,
            ScmProviderConfigReader providerReader,
            ScmPrService scmPrService,
            RunPrMergeTransitions transitions,
            RunWorkerQueueRepository queue,
            WorkerRegistrationSession registration,
            RunWork work
    ) {
        void poll() {
            service.pollAwaitingMergeRuns(registration, queue, transitions);
        }
    }

    /** Сетка моков: проект со SCM-провайдером gitverse (или без него, если withProvider=false). */
    private Fixture fixture(UUID runId, List<RunRepositoryEntity> repositories) {
        return fixture(runId, repositories, true);
    }

    private Fixture fixture(UUID runId, List<RunRepositoryEntity> repositories, boolean withProvider) {
        UUID projectId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("flow@1.0")
                .flowSnapshotJson("{\"nodes\":[]}")
                .publishMode(RunPublishMode.PR)
                .workBranch("codex/test")
                .status(RunStatus.AWAITING_MERGE)
                .currentNodeId("terminal_node")
                .featureRequest("feature")
                .createdBy("tester")
                .createdAt(Instant.now())
                .publishStatus(RunPublishStatus.SUCCEEDED)
                .build();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ScmProviderConfigReader scmProviderConfigReader = Mockito.mock(ScmProviderConfigReader.class);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunPrMergeTransitions transitions = Mockito.mock(RunPrMergeTransitions.class);
        RunWorkerQueueRepository queue = Mockito.mock(RunWorkerQueueRepository.class);
        WorkerRegistrationSession registration = Mockito.mock(WorkerRegistrationSession.class);
        var owner = new Identity("worker-1", UUID.randomUUID());
        var work = new RunWork(runId, owner.workerId(), owner.incarnationId(), 1, run.getCurrentNodeId(), null);
        Mockito.when(registration.identity()).thenReturn(owner);
        Mockito.when(registration.canAccessOwnedWorkspace()).thenReturn(true);
        Mockito.when(queue.findOwnedAwaitingMerge(owner, null, 50)).thenReturn(List.of(work));
        Mockito.when(queue.findOwnedRun(owner, runId)).thenReturn(Optional.of(
                new RunWorkerQueueRepository.OwnedRun(work, RunStatus.AWAITING_MERGE)));

        Project project = Project.builder()
                .id(projectId)
                .name("project")
                .teamId(UUID.randomUUID())
                .status(ProjectStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .scmProviderId(withProvider ? UUID.randomUUID() : null)
                .build();

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(repositories);
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        if (withProvider) {
            Mockito.when(scmProviderConfigReader.getRequired(project.getScmProviderId()))
                    .thenReturn(ScmProviderConfig.builder()
                            .id(project.getScmProviderId())
                            .name("gitverse")
                            .scmProvider("gitverse")
                            .apiBaseUrl("https://gitverse.com")
                            .username("user")
                            .apiToken("token")
                            .build());
            Mockito.when(scmProviderRegistry.normalizeScmProvider("gitverse")).thenReturn("gitverse");
            Mockito.when(scmProviderRegistry.normalizeScmApiBaseUrl("gitverse", "https://gitverse.com"))
                    .thenReturn("https://api");
        }
        for (RunRepositoryEntity repository : repositories) {
            Mockito.when(scmPrService.parsePrUrl(repository.getPrUrl()))
                    .thenReturn(new PrCoordinates("owner", repository.getAlias(), repository.getPrNumber()));
        }

        RunPrStateService service = new RunPrStateService(
                runRepository,
                runRepositoryRepository,
                projectRepository,
                scmProviderConfigReader,
                scmProviderRegistry,
                scmPrService
        );
        return new Fixture(service, scmProviderConfigReader, scmPrService, transitions, queue, registration, work);
    }

    private RunRepositoryEntity repository(UUID runId, String alias, int prNumber) {
        return RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .alias(alias)
                .repoUrl("https://gitverse.com/owner/" + alias + ".git")
                .prUrl("https://gitverse.com/owner/" + alias + "/pulls/" + prNumber)
                .prNumber(prNumber)
                .publishStatus(RunPublishStatus.SUCCEEDED)
                .createdAt(Instant.now())
                .build();
    }

    private RunPrStateView view(RunRepositoryEntity repository, boolean merged, boolean closed, String sha) {
        return new RunPrStateView(repository.getAlias(), repository.getPrUrl(), repository.getPrNumber(),
                merged, closed, sha, false);
    }
}
