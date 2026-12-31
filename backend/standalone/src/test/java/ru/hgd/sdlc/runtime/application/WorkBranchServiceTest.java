package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

class WorkBranchServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void checkoutFailsWhenWorkBranchExistsOnRemote() throws Exception {
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.any(), Mockito.anyList(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> new CommandResult(
                        0, "0123456789abcdef\trefs/heads/feature-x\n", "", "stdout.log", "stderr.log"));

        WorkBranchService service = service(gitCommandRunner);
        RunEntity run = run("feature-x");
        RunRepositoryWorkspace repository = repository(run, "main", "feature-x");

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.runGitCheckout(run, repository)
        );
        Assertions.assertEquals("CHECKOUT_FAILED", ex.getErrorCode());
        Assertions.assertTrue(ex.getMessage().contains("already exists on remote"));
    }

    @Test
    void checkoutFailsWhenWorkBranchEqualsRepositoryTargetBranch() throws Exception {
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        WorkBranchService service = service(gitCommandRunner);
        RunEntity run = run("main");
        RunRepositoryWorkspace repository = repository(run, "main", "main");

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.runGitCheckout(run, repository)
        );
        Assertions.assertEquals("CHECKOUT_FAILED", ex.getErrorCode());
        Assertions.assertTrue(ex.getMessage().contains("must differ from target_branch"));
        Mockito.verifyNoInteractions(gitCommandRunner);
    }

    @Test
    void checkoutStopsAndReportsLsRemoteError() throws Exception {
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        String gitError = "fatal: could not read Username for 'https://github.com': Device not configured";
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.any(), Mockito.anyList(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any(), Mockito.any()))
                .thenReturn(new CommandResult(128, "", gitError, "stdout.log", "stderr.log"));

        WorkBranchService service = service(gitCommandRunner);
        RunEntity run = run("feature-x");

        NodeFailureException ex = Assertions.assertThrows(
                NodeFailureException.class,
                () -> service.runGitCheckout(run, repository(run, "main", "feature-x"))
        );

        Assertions.assertEquals("CHECKOUT_FAILED", ex.getErrorCode());
        Assertions.assertTrue(ex.getMessage().contains("git ls-remote failed with exit code 128"));
        Assertions.assertTrue(ex.getMessage().contains(gitError));
        Assertions.assertTrue(ex.getMessage().contains("stderr_log=stderr.log"));
        Assertions.assertEquals(128, ex.getDetails().get("exit_code"));
        Assertions.assertEquals("stderr.log", ex.getDetails().get("stderr_path"));
        Mockito.verify(gitCommandRunner, Mockito.times(1)).runGitCommand(
                Mockito.any(), Mockito.argThat(command -> command.contains("ls-remote")), Mockito.any(),
                Mockito.anyInt(), Mockito.any(), Mockito.any());
    }

    @Test
    void checkoutProceedsWhenRemoteWorkBranchMissing() throws Exception {
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.any(), Mockito.anyList(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    List<String> command = invocation.getArgument(1);
                    if (command.contains("clone") || command.contains("ls-remote")) {
                        Assertions.assertEquals(tempDir.resolve("run-root"), invocation.getArgument(2, Path.class));
                    }
                    if (command.contains("ls-remote")) {
                        return new CommandResult(0, "", "", "stdout.log", "stderr.log");
                    }
                    if (command.contains("show-ref")) {
                        return new CommandResult(1, "", "", "stdout.log", "stderr.log");
                    }
                    return new CommandResult(0, "ok", "", "stdout.log", "stderr.log");
                });

        WorkBranchService service = service(gitCommandRunner);
        RunEntity run = run("feature-x");
        RunRepositoryWorkspace repository = repository(run, "main", "feature-x");

        CommandResult result = service.runGitCheckout(run, repository);
        Assertions.assertEquals(0, result.exitCode());
    }

    @Test
    void checkoutSkipsRemoteWorkBranchCheckForDebugRun() throws Exception {
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.any(), Mockito.anyList(), Mockito.any(), Mockito.anyInt(),
                        Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    List<String> command = invocation.getArgument(1);
                    if (command.contains("ls-remote")) {
                        return new CommandResult(0, "0123456789abcdef\trefs/heads/feature-x\n", "", "stdout.log", "stderr.log");
                    }
                    if (command.contains("show-ref")) {
                        return new CommandResult(1, "", "", "stdout.log", "stderr.log");
                    }
                    return new CommandResult(0, "ok", "", "stdout.log", "stderr.log");
                });

        WorkBranchService service = service(gitCommandRunner);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .targetBranch("main")
                .workBranch("feature-x")
                .debugMode(true)
                .build();
        RunRepositoryWorkspace repository = repository(run, "main", "feature-x");

        CommandResult result = service.runGitCheckout(run, repository);
        Assertions.assertEquals(0, result.exitCode());
        Mockito.verify(gitCommandRunner, Mockito.never()).runGitCommand(
                Mockito.any(), Mockito.argThat(cmd -> cmd.contains("ls-remote")), Mockito.any(), Mockito.anyInt(),
                Mockito.any(), Mockito.any());
    }

    private WorkBranchService service(RunGitCommandRunner gitCommandRunner) throws IOException {
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Path runRoot = tempDir.resolve("run-root");
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(Mockito.any(RunEntity.class))).thenReturn(runRoot);
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(runRoot)).thenReturn(runRoot.resolve(".hgsdlc"));
        Mockito.when(runWorkspacePaths.resolveRuntimeLogsRoot(Mockito.any(RunEntity.class)))
                .thenReturn(runRoot.resolve(".hgsdlc/logs"));

        WorkspacePort workspacePort = new DefaultWorkspaceAdapter();
        return new WorkBranchService(
                gitCommandRunner,
                runWorkspacePaths,
                gitProperties(30),
                workspacePort,
                new WorkspaceFs(workspacePort),
                Mockito.mock(AuditTxService.class),
                new JsonPayloads(new ObjectMapper()),
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderConfigReader.class),
                new ScmGitAuthService()
        );
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }

    private RunEntity run(String workBranch) {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .targetBranch("main")
                .workBranch(workBranch)
                .build();
    }

    private RunRepositoryWorkspace repository(RunEntity run, String targetBranch, String workBranch) {
        return new RunRepositoryWorkspace(
                run.getId(),
                "main",
                tempDir.resolve("run-root").resolve("main"),
                "https://example.com/repo.git",
                targetBranch,
                workBranch,
                "base-sha"
        );
    }
}
