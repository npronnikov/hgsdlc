package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.TaskExecutor;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RunPublishService;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.publication.ScmApiClient;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

class RunPublishServiceTest {

    @Test
    void publishRunBlocksWhenQuarantineRestoreFails() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .status(RunStatus.WAITING_PUBLISH)
                .publishMode(RunPublishMode.LOCAL)
                .targetBranch("main")
                .workBranch("codex/test")
                .flowCanonicalName("flow@1.0")
                .featureRequest("feature")
                .build();

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        TaskExecutor taskExecutor = Runnable::run;
        ScmApiClient scmApiClient = Mockito.mock(ScmApiClient.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);

        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/workspace"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/tmp/workspace")))
                .thenReturn(Path.of("/tmp/workspace/.hgsdlc"));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);

        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("bot");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("bot@example.com");

        Mockito.when(processExecutionPort.execute(ArgumentMatchers.any())).thenReturn(
                new ProcessExecutionPort.ProcessExecutionResult(0, "ok", "", "stdout", "stderr")
        );

        Mockito.doThrow(new ValidationException("restore failed"))
                .when(quarantineService)
                .restoreForPublish(run, Path.of("/tmp/workspace"));

        RunPublishService service = new RunPublishService(
                runRepository,
                projectRepository,
                publishPipelineTxService,
                processExecutionPort,
                settingsService,
                taskExecutor,
                scmApiClient,
                runWorkspacePaths,
                quarantineService,
                new ClassPathResource("runtime/publish-commit-message-template.txt"),
                new ClassPathResource("runtime/publish-pr-body-template.md")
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
}
