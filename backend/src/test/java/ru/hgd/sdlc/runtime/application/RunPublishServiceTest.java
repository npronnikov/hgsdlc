package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.IOException;
import java.util.ArrayList;
import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RunPublishServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void publishRunBlocksWhenQuarantineRestoreFails() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.LOCAL);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);

        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("bot");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("bot@example.com");

        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenReturn(ok());

        Mockito.doThrow(new ValidationException("restore failed"))
                .when(quarantineService)
                .restoreForPublish(run, projectRootFor(run));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService
        );

        service.publishRun(runId);

        Mockito.verify(publishPipelineTxService).markPublishRunning(runId);
        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("commit"),
                Mockito.eq("QUARANTINE_RESTORE_FAILED"),
                Mockito.contains("restore failed")
        );
        Mockito.verify(publishPipelineTxService, Mockito.never()).markPublishCommitSucceeded(Mockito.any(), Mockito.any());
    }

    @Test
    void directPushFailsWhenTargetBranchIsNotAncestor() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        run.setPublishCommitSha("abc123");
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        SettingsService settingsService = runtimeSettingsService("token-1");
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            List<String> command = request.command();
            if (command.contains("merge-base")) {
                return fail("target moved");
            }
            return ok();
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService
        );

        service.publishRun(runId);

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("TARGET_BRANCH_MOVED"),
                Mockito.contains("Target branch moved")
        );
    }

    @Test
    void directPushMapsNonFastForwardToTargetPushRejected() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        run.setPublishCommitSha("abc123");
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        SettingsService settingsService = runtimeSettingsService("token-1");
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            List<String> command = request.command();
            if (command.stream().anyMatch(part -> part.contains("HEAD:main"))) {
                return fail("non-fast-forward");
            }
            return ok();
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService
        );

        service.publishRun(runId);

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("push"),
                Mockito.eq("TARGET_PUSH_REJECTED"),
                Mockito.contains("Push rejected")
        );
    }

    @Test
    void directPushHappyPathCompletes() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.DIRECT_PUSH);
        run.setPublishCommitSha("abc123");
        UUID projectId = run.getProjectId();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        SettingsService settingsService = runtimeSettingsService("token-1");
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(baseProject(projectId)));
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenReturn(ok());

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService
        );

        service.publishRun(runId);

        Mockito.verify(publishPipelineTxService).markPublishPushSucceeded(runId);
        Mockito.verify(publishPipelineTxService).markPublishCompleted(runId);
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
        SettingsService settingsService = runtimeSettingsService("token-1");
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        RunRepositoryWorkspaceService repositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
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
            if (request.command().contains("status")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "M file.txt\n", "", "stdout", "stderr");
            }
            if (request.command().contains("rev-parse")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "abc123\n", "", "stdout", "stderr");
            }
            return ok();
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService,
                defaultTemplateService(),
                defaultStepContextResolver(),
                runBranchSyncService,
                repositoryWorkspaceService
        );

        service.publishRun(runId);

        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, back);
        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, front);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, back);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, front);
        Mockito.verify(runBranchSyncService).pushWorkBranch(run, back, "origin");
        Mockito.verify(runBranchSyncService).pushWorkBranch(run, front, "origin");
        Mockito.verify(publishPipelineTxService).markPublishCompleted(runId);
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
        SettingsService settingsService = runtimeSettingsService("token-1");
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);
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
            if (request.command().contains("rev-parse")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "abc123\n", "", "stdout", "stderr");
            }
            return ok();
        });

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService,
                templateService,
                stepContextResolver
        );

        service.publishRun(runId);

        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.atLeastOnce()).execute(captor.capture());
        boolean commitMessageRendered = captor.getAllValues().stream()
                .map(ProcessExecutionPort.ProcessExecutionRequest::command)
                .anyMatch(command -> command.contains("commit")
                        && command.contains("-m")
                        && command.contains("HG-42: flow@1.0"));
        org.junit.jupiter.api.Assertions.assertTrue(commitMessageRendered);
        Mockito.verify(publishPipelineTxService).markPublishCommitSucceeded(runId, "abc123");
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
        SettingsService settingsService = runtimeSettingsService("token-1");
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);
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
        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenReturn(ok());

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService,
                templateService,
                stepContextResolver
        );

        service.publishRun(runId);

        Mockito.verify(publishPipelineTxService).markPublishFailed(
                Mockito.eq(runId),
                Mockito.eq("commit"),
                Mockito.eq("TEMPLATE_VAR_UNRESOLVED"),
                Mockito.contains("unresolved")
        );
        Mockito.verify(publishPipelineTxService, Mockito.never()).markPublishCommitSucceeded(Mockito.any(), Mockito.any());
    }

    @Test
    void localPublishCommitExcludesRuntimeOwnedAgentFilesAndPreservesTrackedOriginals() throws Exception {
        Path repo = Files.createTempDirectory("publish-quarantine");
        git(repo, "init");
        git(repo, "config", "user.name", "Tester");
        git(repo, "config", "user.email", "tester@example.com");
        Files.createDirectories(repo.resolve(".qwen"));
        Files.writeString(repo.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        git(repo, "add", ".");
        git(repo, "commit", "-m", "seed");

        UUID runId = UUID.randomUUID();
        RunEntity run = baseRun(runId, RunPublishMode.LOCAL);
        run.setWorkspaceRoot(repo.toString());
        run.setFlowSnapshotJson("{\"coding_agent\":\"qwen\"}");
        run.setStatus(RunStatus.WAITING_PUBLISH);

        SettingsService settingsService = runtimeSettingsService("token-1");
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("qwen");

        AgentWorkspaceQuarantineService quarantineService = new AgentWorkspaceQuarantineService(
                new DefaultWorkspaceAdapter(),
                new com.fasterxml.jackson.databind.ObjectMapper(),
                settingsService
        );
        quarantineService.quarantineCurrentAgentWorkspace(run, repo);
        Files.createDirectories(repo.resolve(".qwen/skills/runtime-skill"));
        Files.writeString(repo.resolve(".qwen/settings.json"), "{\"mode\":\"runtime\"}\n", StandardCharsets.UTF_8);
        Files.writeString(repo.resolve(".qwen/skills/runtime-skill/SKILL.md"), "runtime\n", StandardCharsets.UTF_8);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = new DefaultProcessExecutionAdapter(runRepository);
        TaskExecutor taskExecutor = Runnable::run;
        ScmProviderRegistry scmProviderRegistry = Mockito.mock(ScmProviderRegistry.class);
        ScmPrService scmPrService = Mockito.mock(ScmPrService.class);
        RunWorkspacePaths runWorkspacePaths = workspacePaths(run);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        RunPublishService service = newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService
        );

        service.publishRun(runId);

        String commitText = gitOutput(repo, "show", "--stat", "HEAD");
        org.junit.jupiter.api.Assertions.assertFalse(commitText.contains(".qwen/skills/runtime-skill/SKILL.md"));
        org.junit.jupiter.api.Assertions.assertFalse(commitText.contains("D\t.qwen/settings.json"));
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            TaskExecutor taskExecutor,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            AgentWorkspaceQuarantineService quarantineService
    ) {
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService,
                defaultTemplateService(),
                defaultStepContextResolver()
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            TaskExecutor taskExecutor,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            AgentWorkspaceQuarantineService quarantineService,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver
    ) {
        return newService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService,
                projectPublicationTemplateService,
                stepContextResolver,
                Mockito.mock(RunBranchSyncService.class),
                null
        );
    }

    private RunPublishService newService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            TaskExecutor taskExecutor,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            AgentWorkspaceQuarantineService quarantineService,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        return new RunPublishService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmProviderRegistry,
                scmPrService,
                runWorkspacePaths,
                quarantineService,
                runBranchSyncService,
                runRepositoryWorkspaceService,
                projectPublicationTemplateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer()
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
                .publishMode(publishMode)
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("flow@1.0")
                .featureRequest("feature")
                .pushStatus(RunPublishStatus.PENDING)
                .prStatus(RunPublishStatus.SKIPPED)
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();
    }

    private Project baseProject(UUID projectId) {
        return Project.builder()
                .id(projectId)
                .name("demo")
                .repoUrl("https://example.com/repo.git")
                .defaultBranch("main")
                .status(ProjectStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    private SettingsService runtimeSettingsService(String token) {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("bot");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("bot@example.com");
        Mockito.when(runtimeSettings.scmApiToken()).thenReturn(token);
        Mockito.when(runtimeSettings.gitUsername()).thenReturn("bot");
        return settingsService;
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

    private ProcessExecutionPort.ProcessExecutionResult ok() {
        return new ProcessExecutionPort.ProcessExecutionResult(0, "ok", "", "stdout", "stderr");
    }

    private ProcessExecutionPort.ProcessExecutionResult fail(String stderr) {
        return new ProcessExecutionPort.ProcessExecutionResult(1, "", stderr, "stdout", "stderr");
    }

    private void git(Path repo, String... args) throws Exception {
        Process process = new ProcessBuilder(command(args)).directory(repo.toFile()).redirectErrorStream(true).start();
        int exitCode = process.waitFor();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (exitCode != 0) {
            throw new IOException(output);
        }
    }

    private String gitOutput(Path repo, String... args) throws Exception {
        Process process = new ProcessBuilder(command(args)).directory(repo.toFile()).redirectErrorStream(true).start();
        int exitCode = process.waitFor();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (exitCode != 0) {
            throw new IOException(output);
        }
        return output;
    }

    private List<String> command(String... args) {
        ArrayList<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        return command;
    }
}
