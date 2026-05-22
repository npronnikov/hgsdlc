package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RunBranchSyncServiceTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "0123456789abcdef0123456789abcdef01234567",
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    })
    void isCommitObjectIdPeelsCommitAndRequiresExactResolvedId(String commitSha) throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null
        );
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId),
                Mockito.anyList(),
                Mockito.eq(repository.root()),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        )).thenReturn(new CommandResult(0, commitSha + "\n", "", "stdout", "stderr"));
        RunBranchSyncService service = service(gitCommandRunner, runWorkspacePaths);

        boolean result = service.isCommitObjectId(run, repository, commitSha);

        Assertions.assertTrue(result);
        ArgumentCaptor<List<String>> commandCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner).runGitCommand(
                Mockito.eq(runId),
                commandCaptor.capture(),
                Mockito.eq(repository.root()),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        );
        Assertions.assertEquals(List.of(
                "git", "-C", repository.root().toString(),
                "rev-parse", "--verify", commitSha + "^{commit}"
        ), commandCaptor.getValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HEAD", "refs/heads/main", "--help", "-n1", "abc123", "0123456789abcdef0123456789abcdef012345678"})
    void isCommitObjectIdRejectsNonFullObjectIdsWithoutRunningGit(String objectId) {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null
        );
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunBranchSyncService service = service(gitCommandRunner, Mockito.mock(RunWorkspacePaths.class));

        Assertions.assertFalse(service.isCommitObjectId(run, repository, objectId));
        Mockito.verifyNoInteractions(gitCommandRunner);
    }

    @Test
    void isCommitObjectIdRejectsMissingNonCommitAndNonExactResolution() throws Exception {
        UUID runId = UUID.randomUUID();
        String commitSha = "0123456789abcdef0123456789abcdef01234567";
        String sha256 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null
        );
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId),
                Mockito.anyList(),
                Mockito.eq(repository.root()),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        )).thenReturn(new CommandResult(1, "", "not a commit", "stdout", "stderr"))
                .thenReturn(new CommandResult(0, sha256 + "\n", "", "stdout", "stderr"));
        RunBranchSyncService service = service(gitCommandRunner, runWorkspacePaths);

        Assertions.assertFalse(service.isCommitObjectId(run, repository, commitSha));
        Assertions.assertFalse(service.isCommitObjectId(run, repository, commitSha));
    }

    @Test
    void pushWorkBranchUsesProjectScmProviderForHttpsRepository() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID providerId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .workBranch("run/" + runId)
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                Path.of("/workspace/main"),
                "https://github.example.com/org/repo.git",
                "main",
                "run/" + runId,
                null
        );
        Project project = Project.builder()
                .id(projectId)
                .scmProviderId(providerId)
                .build();
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setId(providerId);
        provider.setName("GitHub Enterprise");
        provider.setScmProvider("github");
        provider.setApiBaseUrl("https://github.example.com/api/v3");
        provider.setUsername("git-bot");
        provider.setApiToken("provider-token");

        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ScmProviderConfigService scmProviderConfigService = Mockito.mock(ScmProviderConfigService.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(scmProviderConfigService.getRequired(providerId)).thenReturn(provider);
        Mockito.when(gitCommandRunner.runGitCommand(
                        Mockito.eq(runId),
                        Mockito.anyList(),
                        Mockito.eq(repository.root()),
                        Mockito.any(Path.class),
                        Mockito.any(Path.class)
                ))
                .thenReturn(new CommandResult(0, "", "", "stdout", "stderr"));

        RunBranchSyncService service = new RunBranchSyncService(
                gitCommandRunner,
                runWorkspacePaths,
                settingsService,
                projectRepository,
                scmProviderConfigService,
                new ScmGitAuthService()
        );

        service.pushWorkBranch(run, repository, "origin");

        ArgumentCaptor<List<String>> commandCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner).runGitCommand(
                Mockito.eq(runId),
                commandCaptor.capture(),
                Mockito.eq(repository.root()),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        );
        List<String> command = commandCaptor.getValue();
        Assertions.assertEquals("git", command.get(0));
        Assertions.assertEquals("-c", command.get(1));
        Assertions.assertTrue(command.get(2).startsWith("http.extraHeader=Authorization: Basic "));
        Assertions.assertTrue(command.containsAll(List.of(
                "-C",
                repository.root().toString(),
                "push",
                "--set-upstream",
                "origin",
                repository.workBranch()
        )));
        Assertions.assertFalse(command.contains("--force"), "regular run must push without --force: " + command);
        Mockito.verify(settingsService, Mockito.never()).getRuntimeSettings();
    }

    @Test
    void pushWorkBranchForcesForDebugRun() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .workBranch("debug/" + runId)
                .debugMode(true)
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                Path.of("/workspace/main"),
                "https://github.example.com/org/repo.git",
                "main",
                "debug/" + runId,
                null
        );

        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(gitCommandRunner.runGitCommand(
                        Mockito.eq(runId),
                        Mockito.anyList(),
                        Mockito.eq(repository.root()),
                        Mockito.any(Path.class),
                        Mockito.any(Path.class)
                ))
                .thenReturn(new CommandResult(0, "", "", "stdout", "stderr"));

        RunBranchSyncService service = new RunBranchSyncService(
                gitCommandRunner,
                runWorkspacePaths,
                Mockito.mock(SettingsService.class),
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderConfigService.class),
                new ScmGitAuthService()
        );

        service.pushWorkBranch(run, repository, "origin");

        ArgumentCaptor<List<String>> commandCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner).runGitCommand(
                Mockito.eq(runId),
                commandCaptor.capture(),
                Mockito.eq(repository.root()),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        );
        List<String> command = commandCaptor.getValue();
        Assertions.assertTrue(command.containsAll(List.of("push", "--force", "--set-upstream", "origin", repository.workBranch())),
                "debug run must force-push its work branch: " + command);
    }

    private RunBranchSyncService service(
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths
    ) {
        return new RunBranchSyncService(
                gitCommandRunner,
                runWorkspacePaths,
                Mockito.mock(SettingsService.class),
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderConfigService.class),
                new ScmGitAuthService()
        );
    }
}
