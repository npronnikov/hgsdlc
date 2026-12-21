package ru.hgd.sdlc.runtime.application;

import ru.hgd.sdlc.runtime.support.RunRepositoryWorkspaceFixture;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.nio.file.Path;
import java.nio.file.Files;
import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.Base64;
import java.nio.charset.StandardCharsets;

class RunPublishServiceTest {

    @TempDir
    Path tempDir;


    @Test
    void directPushFailsWhenTargetBranchIsNotAncestor() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        RunBranchSyncService sync = Mockito.mock(RunBranchSyncService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(), defaultStepContextResolver(), sync,
                defaultRepositoryWorkspaceService(runWorkspacePaths)
        );
        Mockito.doThrow(new RunBranchSyncService.BranchSyncException("push", "TARGET_NOT_ANCESTOR",
                "The publish commit does not fast-forward the remote ref"))
                .when(sync).pushCommitWithLease(Mockito.eq(run), Mockito.any(), Mockito.eq("origin"),
                        Mockito.eq("main"), Mockito.anyString(), Mockito.anyString(), Mockito.eq(true));

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("TARGET_NOT_ANCESTOR"),
                Mockito.contains("remote ref still points")
        );
        Mockito.verify(publishPipelineTxService).finishOwnedPush(Mockito.any(), Mockito.eq("main"),
                Mockito.any(), Mockito.eq(RunPublishStatus.FAILED));
        Mockito.verify(publishPipelineTxService, Mockito.never()).markPublishCompleted(runId);
    }

    // PR sber/hgsdlc#33: живой ACP-процесс рана, ушедшего в PUBLISH_FAILED, оставался в
    // IDLE и держал слот acp_max_live_processes до самого рестарта бэкенда. Стоп должен
    // идти сразу после фиксации PUBLISH_FAILED (отдельная закоммиченная транзакция), по
    // образцу success-путей; retry-publish пересоздаст процесс через ensureRunProcess.
    @Test
    void publishFailureStopsAcpProcessAfterPublishFailedCommitted() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        RunBranchSyncService sync = Mockito.mock(RunBranchSyncService.class);
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setUsername("bot");
        provider.setApiToken("token-1");
        Mockito.when(providerService.getRequired(Mockito.any())).thenReturn(provider);
        ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort acpProcessLifecyclePort =
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitProperties(30),
                Mockito.mock(ScmProviderRegistry.class),
                Mockito.mock(ScmPrService.class),
                workspacePaths(run),
                defaultTemplateService(),
                defaultStepContextResolver(),
                sync,
                defaultRepositoryWorkspaceService(workspacePaths(run)),
                Mockito.mock(RunRepositoryRepository.class),
                providerService,
                acpProcessLifecyclePort
        );

        Mockito.doThrow(new RunBranchSyncService.BranchSyncException("push", "TARGET_NOT_ANCESTOR",
                "The publish commit does not fast-forward the remote ref"))
                .when(sync).pushCommitWithLease(Mockito.eq(run), Mockito.any(), Mockito.eq("origin"),
                        Mockito.eq("main"), Mockito.anyString(), Mockito.anyString(), Mockito.eq(true));
        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("TARGET_NOT_ANCESTOR"),
                Mockito.contains("remote ref still points")
        );
        Mockito.verify(acpProcessLifecyclePort).stop(runId, "publish failed");
        org.mockito.InOrder inOrder = Mockito.inOrder(publishPipelineTxService, acpProcessLifecyclePort);
        inOrder.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("TARGET_NOT_ANCESTOR"),
                Mockito.contains("remote ref still points")
        );
        inOrder.verify(acpProcessLifecyclePort).stop(runId, "publish failed");
    }

    // Тот же лик в ветке WORKSPACE_CLEARED: beginPublishLocked фиксирует PUBLISH_FAILED
    // и раньше не останавливал процесс вообще (PR sber/hgsdlc#33, комментарий ревью).
    @Test
    void workspaceClearedRunStopsAcpProcessAfterPublishFailedCommitted() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        run.setClearedAt(Instant.now());

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort acpProcessLifecyclePort =
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitProperties(30),
                Mockito.mock(ScmProviderRegistry.class),
                Mockito.mock(ScmPrService.class),
                workspacePaths(run),
                defaultTemplateService(),
                defaultStepContextResolver(),
                Mockito.mock(RunBranchSyncService.class),
                defaultRepositoryWorkspaceService(workspacePaths(run)),
                Mockito.mock(RunRepositoryRepository.class),
                providerService,
                acpProcessLifecyclePort
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("publish"),
                Mockito.eq("WORKSPACE_CLEARED"),
                Mockito.contains("workspace was cleaned")
        );
        Mockito.verify(acpProcessLifecyclePort).stop(runId, "publish failed");
        Mockito.verifyNoInteractions(processExecutionPort);
    }

    @Test
    void directPushReportsUnconfirmedPushWhenRemoteRemainsAtReservedValue() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        var sync = Mockito.mock(RunBranchSyncService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(), defaultStepContextResolver(), sync,
                defaultRepositoryWorkspaceService(runWorkspacePaths)
        );
        Mockito.doThrow(new RunBranchSyncService.BranchSyncException("push", "PUBLISH_PUSH_UNCONFIRMED",
                "The remote did not confirm the conditional push"))
                .when(sync).pushCommitWithLease(Mockito.eq(run), Mockito.any(), Mockito.eq("origin"),
                        Mockito.eq("main"), Mockito.anyString(), Mockito.anyString(), Mockito.eq(true));

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("PUBLISH_PUSH_UNCONFIRMED"),
                Mockito.contains("remote ref still points")
        );
        Mockito.verify(publishPipelineTxService).finishOwnedPush(Mockito.any(), Mockito.eq("main"),
                Mockito.any(), Mockito.eq(RunPublishStatus.FAILED));
        Mockito.verify(publishPipelineTxService, Mockito.never()).markPublishCompleted(runId);
    }

    @Test
    void prPushRejectsRemoteRefChangedAfterReservation() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation ->
                gitResult(invocation.<ProcessExecutionPort.ProcessExecutionRequest>getArgument(0).command()));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(),
                defaultStepContextResolver(),
                runBranchSyncService,
                defaultRepositoryWorkspaceService(runWorkspacePaths)
        );

        Mockito.doReturn(Optional.empty(), Optional.of("b".repeat(40))).when(runBranchSyncService)
                .readRemoteHead(Mockito.eq(run), Mockito.any(), Mockito.eq("origin"), Mockito.eq(run.getWorkBranch()));
        Mockito.doThrow(new RunBranchSyncService.BranchSyncException("push", "PUBLISH_PUSH_UNCONFIRMED",
                "The remote did not confirm the conditional push"))
                .when(runBranchSyncService).pushCommitWithLease(Mockito.eq(run), Mockito.any(), Mockito.eq("origin"),
                        Mockito.eq(run.getWorkBranch()), Mockito.anyString(), Mockito.isNull(), Mockito.eq(false));
        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("PUBLISH_REMOTE_CHANGED"),
                Mockito.contains("remote ref differs from the reserved expectation")
        );
        Mockito.verify(publishPipelineTxService).finishOwnedPush(Mockito.any(), Mockito.eq("main"),
                Mockito.any(), Mockito.eq(RunPublishStatus.FAILED));
        Mockito.verifyNoInteractions(scmPrService);
    }

    @Test
    void prPushReportsUnconfirmedPushWithoutCreatingPullRequest() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation ->
                gitResult(invocation.<ProcessExecutionPort.ProcessExecutionRequest>getArgument(0).command()));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(),
                defaultStepContextResolver(),
                runBranchSyncService,
                defaultRepositoryWorkspaceService(runWorkspacePaths)
        );

        Mockito.doThrow(new RunBranchSyncService.BranchSyncException("push", "PUBLISH_PUSH_UNCONFIRMED",
                "The remote did not confirm the conditional push"))
                .when(runBranchSyncService).pushCommitWithLease(Mockito.eq(run), Mockito.any(), Mockito.eq("origin"),
                        Mockito.eq(run.getWorkBranch()), Mockito.anyString(), Mockito.isNull(), Mockito.eq(false));
        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("PUBLISH_PUSH_UNCONFIRMED"),
                Mockito.contains("remote ref still points")
        );
        Mockito.verify(publishPipelineTxService).finishOwnedPush(Mockito.any(), Mockito.eq("main"),
                Mockito.any(), Mockito.eq(RunPublishStatus.FAILED));
        Mockito.verifyNoInteractions(scmPrService);
    }

    @Test
    void directPushHappyPathCompletes() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation ->
                gitResult(invocation.<ProcessExecutionPort.ProcessExecutionRequest>getArgument(0).command()));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishPushSucceeded(runId, List.of("main"));
        Mockito.verify(publishPipelineTxService).markPublishCompleted(runId);
    }

    @Test
    void directPushUsesSelectedProjectProviderCredentials() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        UUID projectId = run.getProjectId();
        UUID providerId = UUID.randomUUID();
        Project project = baseProject(projectId);
        project.setScmProviderId(providerId);
        ProjectRepository projects = Mockito.mock(ProjectRepository.class);
        Mockito.when(projects.findById(projectId)).thenReturn(Optional.of(project));
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setId(providerId);
        provider.setUsername("provider-user");
        provider.setApiToken("provider-token");
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider);
        var paths = workspacePaths(run);
        var repository = defaultRepositoryWorkspaceService(paths).repositoriesForRun(run).getFirst();
        var commands = Mockito.mock(ru.hgd.sdlc.application.execution.support.RunGitCommandRunner.class);
        Mockito.when(commands.runGitCommand(Mockito.eq(runId), Mockito.anyList(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class)))
                .thenReturn(new ru.hgd.sdlc.application.execution.result.CommandResult(0, "", "", "stdout", "stderr"));
        var sync = new RunBranchSyncService(commands, paths,
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings.class), projects,
                providerService, new ru.hgd.sdlc.application.settings.ScmGitAuthService());
        String expectedRemote = "a".repeat(40);
        String commit = "b".repeat(40);
        sync.pushCommitWithLease(run, repository, "origin", repository.targetBranch(), commit, expectedRemote, true);

        String expectedCredentials = Base64.getEncoder().encodeToString(
                "provider-user:provider-token".getBytes(StandardCharsets.UTF_8));
        Mockito.verify(commands).runGitCommand(Mockito.eq(runId), Mockito.argThat(command ->
                        command.contains("http.extraHeader=Authorization: Basic " + expectedCredentials)
                        && command.contains("--force-with-lease=refs/heads/main:" + expectedRemote)
                        && command.contains(commit + ":refs/heads/main")),
                Mockito.eq(repository.root()), Mockito.any(Path.class), Mockito.any(Path.class));
    }

    @Test
    void branchPublishUsesRepositoryRootsForMultiRepositoryRun() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.BRANCH);
        UUID projectId = run.getProjectId();
        Path runRoot = runWorkspaceRootFor(run);
        Path missingMainRoot = runRoot.resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG);
        Path backRoot = runRoot.resolve("back");
        Path frontRoot = runRoot.resolve("front");
        Files.createDirectories(backRoot.resolve(".git"));
        Files.createDirectories(frontRoot.resolve(".git"));

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        RunRepositoryWorkspaceService repositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(
                runId,
                "back",
                backRoot,
                "https://example.com/back.git",
                "main",
                "codex/test",
                "back-base"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId,
                "front",
                frontRoot,
                "https://example.com/front.git",
                "main",
                "codex/test",
                "front-base"
        );

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(missingMainRoot);
        Mockito.when(repositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            org.junit.jupiter.api.Assertions.assertNotEquals(missingMainRoot, request.workingDirectory());
            if (request.command().contains("--cached")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "M file.txt\n", "", "stdout", "stderr");
            }
            if (request.command().contains("rev-parse")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "abc123\n", "", "stdout", "stderr");
            }
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(),
                defaultStepContextResolver(),
                runBranchSyncService,
                repositoryWorkspaceService,
                runRepositoryRepository
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, back);
        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, front);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, back);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, front);
        Mockito.verify(runBranchSyncService).pushCommitWithLease(run, back, "origin", back.workBranch(), "abc123", null, false);
        Mockito.verify(runBranchSyncService).pushCommitWithLease(run, front, "origin", front.workBranch(), "abc123", null, false);
        Mockito.verify(runRepositoryRepository).updatePublishState(
                runId,
                "back",
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.PENDING,
                "abc123",
                null,
                null
        );
        Mockito.verify(runRepositoryRepository).updatePublishState(
                runId,
                "front",
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.PENDING,
                "abc123",
                null,
                null
        );
        Mockito.verify(publishPipelineTxService).markPublishCompleted(runId);
    }

    @ParameterizedTest
    @EnumSource(value = RunPublishMode.class, names = {"BRANCH", "LOCAL"})
    void publishReusesHeadForEveryCleanRepository(RunPublishMode mode) throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, mode);
        UUID projectId = run.getProjectId();
        Path runRoot = runWorkspaceRootFor(run);
        Path backRoot = runRoot.resolve("back");
        Path frontRoot = runRoot.resolve("front");
        Files.createDirectories(backRoot.resolve(".git"));
        Files.createDirectories(frontRoot.resolve(".git"));

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        RunRepositoryWorkspaceService repositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(
                runId, "back", backRoot, "https://example.com/back.git", "main", "codex/test", "back-base"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId, "front", frontRoot, "https://example.com/front.git", "main", "codex/test", "front-base"
        );

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(repositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            if (request.command().contains("--cached")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "", "", "stdout", "stderr");
            }
            if (request.command().contains("rev-parse")) {
                String sha = request.workingDirectory().equals(backRoot) ? "back-publish-sha" : "front-publish-sha";
                return new ProcessExecutionPort.ProcessExecutionResult(0, sha + "\n", "", "stdout", "stderr");
            }
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(),
                defaultStepContextResolver(),
                runBranchSyncService,
                repositoryWorkspaceService,
                runRepositoryRepository
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(runRepositoryRepository).updatePublishState(
                runId,
                "back",
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.PENDING,
                RunPublishStatus.PENDING,
                "back-publish-sha",
                null,
                null
        );
        Mockito.verify(runRepositoryRepository).updatePublishState(
                runId,
                "front",
                RunPublishStatus.SUCCEEDED,
                RunPublishStatus.PENDING,
                RunPublishStatus.PENDING,
                "front-publish-sha",
                null,
                null
        );
        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.atLeastOnce()).execute(captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(
                0,
                captor.getAllValues().stream()
                        .filter(request -> request.command().contains("commit"))
                        .count()
        );
        Mockito.verify(publishPipelineTxService).markPublishCompleted(runId);
        if (mode == RunPublishMode.LOCAL) {
            Assertions.assertTrue(captor.getAllValues().stream()
                    .noneMatch(request -> request.command().contains("push")));
            Mockito.verify(runBranchSyncService, Mockito.never())
                    .pushCommitWithLease(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
            Mockito.verifyNoInteractions(scmPrService);
        }
    }

    @Test
    void prPublicationUsesOneTemplateSnapshotAcrossRepositoriesAndRefreshesOnRetry() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.PR);
        Path root = runWorkspaceRootFor(run);
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(runId, "back", root.resolve("back"),
                "https://example.com/back.git", "main", "codex/test", "back-base");
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(runId, "front", root.resolve("front"),
                "https://example.com/front.git", "main", "codex/test", "front-base");
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projects = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService pipeline = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort process = Mockito.mock(ProcessExecutionPort.class);
        ScmProviderRegistry providers = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService pullRequests = Mockito.mock(ScmPrService.class);
        RunRepositoryWorkspaceService workspaces = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryRepository repositoryStates = Mockito.mock(RunRepositoryRepository.class);
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        Mockito.when(runs.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projects.findById(run.getProjectId())).thenReturn(Optional.of(baseProject(run.getProjectId())));
        Mockito.when(workspaces.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(templateService.resolveEffectiveTemplates(run.getProjectId())).thenReturn(
                templates(run.getProjectId(), "first commit", "first title", "first body"),
                templates(run.getProjectId(), "second commit", "second title", "second body"));
        Mockito.when(providers.normalizeScmProvider(Mockito.any())).thenReturn("GITHUB");
        Mockito.when(providers.normalizeScmApiBaseUrl(Mockito.any(), Mockito.any())).thenReturn("https://api.example.com");
        Mockito.when(pullRequests.createOrFindPullRequest(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new PrResult("https://example.com/pr/1", 1));
        Mockito.when(process.execute(Mockito.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            if (request.command().contains("--quiet")) {
                return gitResult(request.command());
            }
            if (request.command().contains("--cached")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, " M file\n", "", "stdout", "stderr");
            }
            return new ProcessExecutionPort.ProcessExecutionResult(0,
                    request.command().contains("rev-parse") ? "abc123\n" : "", "", "stdout", "stderr");
        });
        RunWorkspacePaths paths = workspacePaths(run);
        Path messagesRoot = paths.resolveRunScopeRoot(paths.resolveRunWorkspaceRoot(run)).resolve(".runtime/publish");
        RunPublishService service = newService(runs, projects, pipeline, process, gitProperties(30),
                providers, pullRequests, paths, templateService,
                defaultStepContextResolver(), Mockito.mock(RunBranchSyncService.class), workspaces, repositoryStates);

        service.publishOwned(RunPublishOwnerFixture.work(run));
        Mockito.verify(templateService, Mockito.times(1)).resolveEffectiveTemplates(run.getProjectId());
        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> gitCommands =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(process, Mockito.atLeastOnce()).execute(gitCommands.capture());
        List<List<String>> executed = gitCommands.getAllValues().stream()
                .map(ProcessExecutionPort.ProcessExecutionRequest::command).toList();
        Assertions.assertTrue(executed.stream().noneMatch(command -> command.contains("--soft")));
        Assertions.assertTrue(executed.stream().noneMatch(command -> command.contains("--allow-empty")));
        Assertions.assertTrue(executed.stream().anyMatch(command -> command.contains("add") && command.contains("-A")));
        Assertions.assertTrue(executed.stream().anyMatch(command -> command.contains("diff") && command.contains("--cached")));
        Assertions.assertTrue(executed.stream().anyMatch(command -> command.contains("commit") && command.contains("--file")));
        Assertions.assertTrue(executed.stream().anyMatch(command -> command.contains("rev-parse") && command.contains("HEAD")));
        Mockito.verify(pullRequests, Mockito.times(2)).createOrFindPullRequest(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("first title"), Mockito.eq("first body"));
        Assertions.assertEquals("first commit", Files.readString(messagesRoot.resolve("final-commit-message-back.txt")));
        Assertions.assertEquals("first commit", Files.readString(messagesRoot.resolve("final-commit-message-front.txt")));

        // The previous publication reached its PR phase; both PRs were then closed without merge.
        for (String alias : List.of("back", "front")) {
            var stored = RunRepositoryEntity.builder().runId(runId).alias(alias)
                    .publishStatus(RunPublishStatus.SUCCEEDED).pushStatus(RunPublishStatus.SUCCEEDED)
                    .prStatus(RunPublishStatus.FAILED).publishCommitSha("abc123")
                    .prUrl("https://example.com/pr/1").prNumber(1).build();
            Mockito.when(repositoryStates.findByRunIdAndAlias(runId, alias)).thenReturn(Optional.of(stored));
        }
        var coordinates = new PrCoordinates("owner", "repo", 1);
        Mockito.when(pullRequests.parsePrUrl("https://example.com/pr/1")).thenReturn(coordinates);
        Mockito.when(pullRequests.fetchPrState(Mockito.eq(coordinates), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(new PrState(false, true, null));
        service.publishOwned(RunPublishOwnerFixture.work(run));
        Mockito.verify(templateService, Mockito.times(2)).resolveEffectiveTemplates(run.getProjectId());
        Mockito.verify(pullRequests, Mockito.times(2)).createOrFindPullRequest(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("second title"), Mockito.eq("second body"));
        Assertions.assertEquals("first commit", Files.readString(messagesRoot.resolve("final-commit-message-back.txt")));
        Assertions.assertEquals("first commit", Files.readString(messagesRoot.resolve("final-commit-message-front.txt")));
        // журнал действий: одно событие об успехе этапа коммита на публикацию — для первого репозитория, где создан коммит
        Mockito.verify(pipeline, Mockito.times(2)).markPublishCommitSucceeded(runId, "back", "abc123");
        Mockito.verify(pipeline, Mockito.times(2)).markPublishCommitSucceeded(Mockito.any(), Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void localPublishFailsWhenOnlySomeSelectedRepositoriesAreGitWorktrees() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.LOCAL);
        Path runRoot = runWorkspaceRootFor(run);
        Path backRoot = runRoot.resolve("back");
        Path frontRoot = runRoot.resolve("front");
        Files.createDirectories(backRoot.resolve(".git"));

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        RunRepositoryWorkspaceService repositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(
                runId, "back", backRoot, "https://example.com/back.git", "main", "codex/test", "back-base"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId, "front", frontRoot, "https://example.com/front.git", "main", "codex/test", "front-base"
        );

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(repositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            if (request.command().contains("rev-parse") && request.command().contains("--is-inside-work-tree")) {
                return request.workingDirectory().equals(backRoot) ? ok() : exitOne("not a git repository");
            }
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                Mockito.mock(ScmProviderRegistry.class),
                Mockito.mock(ScmPrService.class),
                runWorkspacePaths,
                defaultTemplateService(),
                defaultStepContextResolver(),
                Mockito.mock(RunBranchSyncService.class),
                repositoryWorkspaceService
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("commit"),
                Mockito.eq("WORKSPACE_REPOSITORY_MISSING"),
                Mockito.contains("front")
        );
        Mockito.verify(publishPipelineTxService, Mockito.never()).markPublishCommitSucceeded(Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void finalCommitUsesProjectTemplateWithStepSummary() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.LOCAL);
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"ai_clarify\",\"node_kind\":\"ai\"}]}");

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(templateService.resolveEffectiveTemplates(run.getProjectId())).thenReturn(templates(
                run.getProjectId(),
                "${step.ai_clarify.ticket}: ${run.flow}",
                "Title ${run.id}",
                "Body ${run.feature_request}"
        ));
        Mockito.when(stepContextResolver.resolve(Mockito.same(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of(
                        "id", runId.toString(),
                        "flow", run.getFlowCanonicalName(),
                        "target_branch", run.getTargetBranch(),
                        "feature_request", run.getFeatureRequest(),
                        "created_by", run.getCreatedBy()
                ),
                "env", Map.of(),
                "step", Map.of("ai_clarify", Map.of("ticket", "HG-42"))
        ));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            if (request.command().contains("--quiet")) {
                return gitResult(request.command());
            }
            if (request.command().contains("--cached")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, " M file\n", "", "stdout", "stderr");
            }
            if (request.command().contains("rev-parse")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "abc123\n", "", "stdout", "stderr");
            }
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                templateService,
                stepContextResolver
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.atLeastOnce()).execute(captor.capture());
        List<String> commitCommand = captor.getAllValues().stream()
                .map(ProcessExecutionPort.ProcessExecutionRequest::command)
                .filter(command -> command.contains("commit") && command.contains("--file"))
                .findFirst()
                .orElseThrow();
        int fileOptionIndex = commitCommand.indexOf("--file");
        org.junit.jupiter.api.Assertions.assertTrue(fileOptionIndex > -1);
        String commitMessage = Files.readString(Path.of(commitCommand.get(fileOptionIndex + 1)));
        org.junit.jupiter.api.Assertions.assertTrue(commitMessage.contains("HG-42: flow@1.0"));
        Mockito.verify(publishPipelineTxService).markPublishCommitSucceeded(runId, "main", "abc123");
        Mockito.verify(publishPipelineTxService).markPublishCompleted(runId);
        Assertions.assertTrue(captor.getAllValues().stream()
                .noneMatch(request -> request.command().contains("push")));
        Mockito.verifyNoInteractions(scmPrService);
    }

    @Test
    void finalCommitUsesMessageFileForMultilinePublishTemplate() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.LOCAL);
        run.setFeatureRequest("""
                события об отклонении сделки ЦКП через Фабрику ККСБ

                thirdPartyUri: /v1/deal/ks/update
                thirdParty.method: DealUpdateKsService.update

                audit:
                  description: Пользователь отклоняет сделку ЦКП
                """);
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            if (request.command().contains("--quiet")) {
                return gitResult(request.command());
            }
            if (request.command().contains("--cached")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, " M file\n", "", "stdout", "stderr");
            }
            if (request.command().contains("rev-parse")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "abc123\n", "", "stdout", "stderr");
            }
            return gitResult(request.command());
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                Mockito.mock(ScmProviderRegistry.class),
                Mockito.mock(ScmPrService.class),
                runWorkspacePaths
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.atLeastOnce()).execute(captor.capture());
        List<String> commitCommand = captor.getAllValues().stream()
                .map(ProcessExecutionPort.ProcessExecutionRequest::command)
                .filter(command -> command.contains("commit") && command.contains("--file"))
                .findFirst()
                .orElseThrow();
        int fileOptionIndex = commitCommand.indexOf("--file");
        org.junit.jupiter.api.Assertions.assertTrue(
                fileOptionIndex > -1,
                "publish commit message must be passed through --file"
        );
        org.junit.jupiter.api.Assertions.assertFalse(
                commitCommand.contains("-m"),
                "publish commit must not pass multiline message via -m"
        );
        String message = Files.readString(Path.of(commitCommand.get(fileOptionIndex + 1)));
        org.junit.jupiter.api.Assertions.assertTrue(message.contains("thirdPartyUri: /v1/deal/ks/update"));
        org.junit.jupiter.api.Assertions.assertTrue(message.contains("Пользователь отклоняет сделку ЦКП"));
    }

    @Test
    void missingTemplateVariableFailsPublish() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.LOCAL);
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"ai_clarify\",\"node_kind\":\"ai\"}]}");

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        GitOperationProperties gitOperationProperties = gitProperties(30);
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(templateService.resolveEffectiveTemplates(run.getProjectId())).thenReturn(templates(
                run.getProjectId(),
                "${step.ai_clarify.ticket}",
                "Title ${run.id}",
                "Body ${run.feature_request}"
        ));
        Mockito.when(stepContextResolver.resolve(Mockito.same(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of("id", runId.toString(), "flow", run.getFlowCanonicalName()),
                "env", Map.of(),
                "step", Map.of()
        ));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation ->
                gitResult(invocation.<ProcessExecutionPort.ProcessExecutionRequest>getArgument(0).command()));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                templateService,
                stepContextResolver
        );

        service.publishOwned(RunPublishOwnerFixture.work(run));

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("commit"),
                Mockito.eq("TEMPLATE_VAR_UNRESOLVED"),
                Mockito.contains("unresolved")
        );
        Mockito.verify(publishPipelineTxService, Mockito.never()).markPublishCommitSucceeded(Mockito.any(), Mockito.any(), Mockito.any());
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths
    ) {
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                defaultTemplateService(),
                defaultStepContextResolver()
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver
    ) {
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                projectPublicationTemplateService,
                stepContextResolver,
                Mockito.mock(RunBranchSyncService.class),
                defaultRepositoryWorkspaceService(runWorkspacePaths),
                Mockito.mock(RunRepositoryRepository.class)
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                projectPublicationTemplateService,
                stepContextResolver,
                runBranchSyncService,
                runRepositoryWorkspaceService,
                Mockito.mock(RunRepositoryRepository.class)
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunRepositoryRepository runRepositoryRepository
    ) {
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setUsername("bot");
        provider.setApiToken("token-1");
        Mockito.when(providerService.getRequired(Mockito.any())).thenReturn(provider);
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                projectPublicationTemplateService,
                stepContextResolver,
                runBranchSyncService,
                runRepositoryWorkspaceService,
                runRepositoryRepository,
                providerService
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunRepositoryRepository runRepositoryRepository,
            ScmProviderConfigReader providerService
    ) {
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                projectPublicationTemplateService,
                stepContextResolver,
                runBranchSyncService,
                runRepositoryWorkspaceService,
                runRepositoryRepository,
                providerService,
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort.class)
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            GitOperationProperties gitOperationProperties,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunRepositoryRepository runRepositoryRepository,
            ScmProviderConfigReader providerService,
            ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort acpProcessLifecyclePort
    ) {
        return new RunPublishService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                gitOperationProperties,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                runBranchSyncService,
                runRepositoryWorkspaceService == null
                        ? RunRepositoryWorkspaceFixture.singleRepository(runWorkspacePaths)
                        : runRepositoryWorkspaceService,
                runRepositoryRepository,
                new WorkspaceFs(new DefaultWorkspaceAdapter()),
                projectPublicationTemplateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer(),
                acpProcessLifecyclePort,
                providerService,
                new RunWorkflowLockService(),
                new RunPublishOwnerFixture(runRepository, publishPipelineTxService, runRepositoryRepository, runBranchSyncService).queue
        );
    }

    private ProjectPublicationTemplateService defaultTemplateService() {
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        Mockito.when(templateService.resolveEffectiveTemplates(Mockito.any())).thenAnswer(invocation -> templates(
                invocation.getArgument(0),
                "Runtime publish: run ${run.id}\n\nFlow: ${run.flow}\nWork branch: ${run.work_branch!''}\nTarget branch: ${run.target_branch}\nInitial user request:\n${run.feature_request}",
                "Runtime run ${run.id}: ${run.flow}",
                "Runtime run ${run.id}: ${run.flow}\n\n${run.feature_request}"
        ));
        return templateService;
    }

    private StepContextResolver defaultStepContextResolver() {
        StepContextResolver resolver = Mockito.mock(StepContextResolver.class);
        Mockito.when(resolver.resolve(Mockito.any(), Mockito.any())).thenAnswer(invocation -> {
            RunEntity run = invocation.getArgument(0);
            return Map.of(
                    "run", Map.of(
                            "id", run.getId() == null ? "" : run.getId().toString(),
                            "flow", run.getFlowCanonicalName(),
                            "target_branch", run.getTargetBranch(),
                            "feature_request", run.getFeatureRequest(),
                            "created_by", run.getCreatedBy()
                    ),
                    "env", Map.of(),
                    "step", Map.of()
            );
        });
        return resolver;
    }

    private RunRepositoryWorkspaceService defaultRepositoryWorkspaceService(RunWorkspacePaths runWorkspacePaths) {
        RunRepositoryWorkspaceService service = Mockito.mock(RunRepositoryWorkspaceService.class);
        Mockito.when(service.repositoriesForRun(Mockito.any())).thenAnswer(invocation -> {
            RunEntity run = invocation.getArgument(0);
            return List.of(new RunRepositoryWorkspace(
                    run.getId(),
                    "main",
                    runWorkspacePaths.resolveProjectRoot(run),
                    "https://example.com/repo.git",
                    run.getTargetBranch(),
                    run.getWorkBranch(),
                    "base-sha"
            ));
        });
        return service;
    }

    private ProjectPublicationTemplatesResult templates(
            UUID projectId,
            String commitTemplate,
            String prTitleTemplate,
            String prBodyTemplate
    ) {
        return new ProjectPublicationTemplatesResult(
                projectId,
                commitTemplate,
                prTitleTemplate,
                prBodyTemplate,
                "Approve ${gate.id}",
                "Takeover ${gate.id}",
                false,
                false,
                false,
                false,
                false
        );
    }

    private RunEntity baseRun(UUID runId, RunPublishMode publishMode) {
        return RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .status(RunStatus.WAITING_PUBLISH)
                .publishStatus(RunPublishStatus.PENDING)
                .currentNodeId("complete")
                .publishMode(publishMode)
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("flow@1.0")
                .featureRequest("feature")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();
    }

    private Project baseProject(UUID projectId) {
        return Project.builder()
                .id(projectId)
                .scmProviderId(UUID.randomUUID())
                .name("demo")
                .status(ProjectStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }

    private RunWorkspacePaths workspacePaths(RunEntity run) throws IOException {
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Path runRoot = runWorkspaceRootFor(run);
        Path projectRoot = projectRootFor(run);
        Path runScopeRoot = runRoot.resolve(".hgsdlc").toAbsolutePath().normalize();

        Files.createDirectories(projectRoot);
        Files.createDirectories(runScopeRoot);

        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(paths.resolveRunScopeRoot(runRoot)).thenReturn(runScopeRoot);
        Mockito.when(paths.resolveProjectRoot(run)).thenReturn(projectRoot);
        Mockito.when(paths.resolvePrimaryRepositoryRoot(run)).thenReturn(
                runRoot.resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize()
        );
        return paths;
    }

    private Path runWorkspaceRootFor(RunEntity run) {
        String storedRoot = run.getWorkspaceRoot();
        if (storedRoot != null && !storedRoot.isBlank()) {
            return Path.of(storedRoot).toAbsolutePath().normalize();
        }
        return tempDir.resolve(run.getId().toString()).toAbsolutePath().normalize();
    }

    private Path projectRootFor(RunEntity run) {
        Path runRoot = runWorkspaceRootFor(run);
        if (Files.exists(runRoot.resolve(".git"))) {
            return runRoot;
        }
        return runRoot.resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
    }

    private ProcessExecutionPort.ProcessExecutionResult gitResult(List<String> command) {
        return command.contains("--quiet") && command.contains("diff") ? exitOne("") : ok();
    }

    private ProcessExecutionPort.ProcessExecutionResult ok() {
        return new ProcessExecutionPort.ProcessExecutionResult(0, "ok", "", "stdout", "stderr");
    }

    private ProcessExecutionPort.ProcessExecutionResult exitOne(String stderr) {
        return new ProcessExecutionPort.ProcessExecutionResult(1, "", stderr, "stdout", "stderr");
    }

}
