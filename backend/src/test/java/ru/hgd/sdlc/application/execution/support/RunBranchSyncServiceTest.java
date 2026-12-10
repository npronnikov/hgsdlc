package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RunBranchSyncServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void conditionalPushCreatesAnAbsentRefAndKeepsAConcurrentRemoteUpdate() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("repository"));
        Path remote = Files.createDirectories(tempDir.resolve("remote.git"));
        git(remote, "init", "--bare");
        git(root, "init", "-b", "main");
        git(root, "config", "user.name", "fixture");
        git(root, "config", "user.email", "fixture@example.com");
        git(root, "remote", "add", "origin", remote.toString());
        git(root, "commit", "--allow-empty", "-m", "first commit");
        String first = git(root, "rev-parse", "HEAD").trim();
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).workspaceRoot(tempDir.toString()).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(runId, "main", root, remote.toUri().toString(),
                "main", "run/test", first);
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runs.findById(runId)).thenReturn(Optional.of(run));
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        Mockito.when(paths.resolveRunScopeRoot(tempDir)).thenReturn(tempDir.resolve(".hgsdlc"));
        var service = service(new RunGitCommandRunner(new DefaultProcessExecutionAdapter(runs), gitProperties(10)), paths);

        Assertions.assertEquals(Optional.empty(), service.readRemoteHead(run, repository, "origin", "run/test"));
        var missingTarget = Assertions.assertThrows(RunBranchSyncService.BranchSyncException.class,
                () -> service.pushCommitWithLease(run, repository, "origin", "run/test", first, null, true));
        Assertions.assertEquals("PUBLISH_TARGET_MISSING", missingTarget.errorCode());
        service.pushCommitWithLease(run, repository, "origin", "run/test", first, null, false);
        Assertions.assertEquals(Optional.of(first), service.readRemoteHead(run, repository, "origin", "run/test"));

        git(root, "commit", "--allow-empty", "-m", "concurrent remote update");
        String concurrent = git(root, "rev-parse", "HEAD").trim();
        git(root, "push", "origin", concurrent + ":refs/heads/run/test");
        git(root, "commit", "--allow-empty", "-m", "publication");
        String publish = git(root, "rev-parse", "HEAD").trim();
        service.pinPublishCommit(run, repository, publish);
        service.pinPublishCommit(run, repository, publish);
        Assertions.assertThrows(RunBranchSyncService.BranchSyncException.class,
                () -> service.pinPublishCommit(run, repository, concurrent));
        Assertions.assertEquals(publish, git(root, "rev-parse", "refs/hgsdlc/publish/" + runId + "/main").trim());
        Assertions.assertThrows(RunBranchSyncService.BranchSyncException.class,
                () -> service.pushCommitWithLease(run, repository, "origin", "run/test", publish, first, false));
        Assertions.assertEquals(Optional.of(concurrent), service.readRemoteHead(run, repository, "origin", "run/test"));

        git(root, "checkout", "--detach", first);
        git(root, "commit", "--allow-empty", "-m", "diverging publication");
        String divergent = git(root, "rev-parse", "HEAD").trim();
        var nonFastForward = Assertions.assertThrows(RunBranchSyncService.BranchSyncException.class,
                () -> service.pushCommitWithLease(run, repository, "origin", "run/test", divergent, concurrent, false));
        Assertions.assertEquals("TARGET_NOT_ANCESTOR", nonFastForward.errorCode());
        Assertions.assertEquals(Optional.of(concurrent), service.readRemoteHead(run, repository, "origin", "run/test"));
        service.pushCommitWithLease(run, repository, "origin", "run/test", publish, concurrent, false);
        Assertions.assertEquals(Optional.of(publish), service.readRemoteHead(run, repository, "origin", "run/test"));
    }

    @Test
    void takeoverEntrySnapshotKeepsTechnicalGitIdentity() throws Exception {
        Path repositoryRoot = Files.createDirectories(tempDir.resolve("takeover-entry"));
        Path runRoot = Files.createDirectories(tempDir.resolve("run"));
        git(repositoryRoot, "init", "-b", "main");
        git(repositoryRoot, "config", "user.name", "fixture");
        git(repositoryRoot, "config", "user.email", "fixture@example.com");
        Files.writeString(repositoryRoot.resolve("README.md"), "initial\n");
        git(repositoryRoot, "add", "README.md");
        git(repositoryRoot, "commit", "-m", "initial");

        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).workspaceRoot(runRoot.toString()).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", repositoryRoot, null, "main", "run/test", null);
        SettingsService settings = Mockito.mock(SettingsService.class);
        SettingsService.RuntimeSettings runtime = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settings.getRuntimeSettings()).thenReturn(runtime);
        Mockito.when(settings.getAiTimeoutSeconds()).thenReturn(10);
        Mockito.when(runtime.localGitUsername()).thenReturn("technical");
        Mockito.when(runtime.localGitEmail()).thenReturn("technical@example.com");
        ExecutionRunRepository runs = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runs.findById(runId)).thenReturn(Optional.of(run));
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(paths.resolveRunScopeRoot(runRoot)).thenReturn(runRoot.resolve(".hgsdlc"));
        RunBranchSyncService service = new RunBranchSyncService(
                new RunGitCommandRunner(new DefaultProcessExecutionAdapter(runs), gitProperties(10)),
                paths, settings, Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderConfigService.class), new ScmGitAuthService());

        service.configureLocalGitIdentity(run, repository);
        Files.writeString(repositoryRoot.resolve("README.md"), "takeover change\n");
        service.createHandoffSnapshotCommit(run, repository, "Takeover entry");

        Assertions.assertEquals(List.of("technical", "technical@example.com", "technical",
                        "technical@example.com"),
                git(repositoryRoot, "show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD")
                        .trim().lines().toList());
    }

    @Test
    void snapshotCommitSkipsRedundantStatusAndUsesProvidedMessage() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null);
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(paths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId), Mockito.anyList(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class)
        )).thenAnswer(invocation -> {
            List<String> command = invocation.getArgument(1);
            String output = command.contains("rev-parse") ? "abc123\n" : "";
            return new CommandResult(0, output, "", "stdout", "stderr");
        });

        String sha = service(gitCommandRunner, paths).createHandoffSnapshotCommit(
                run, repository, "Snapshot subject\n\nTakeover-Started-By: alice");

        Assertions.assertEquals("abc123", sha);
        ArgumentCaptor<List<String>> commands = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner, Mockito.times(3)).runGitCommand(
                Mockito.eq(runId), commands.capture(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class));
        Assertions.assertTrue(commands.getAllValues().stream().noneMatch(command -> command.contains("status")));
        Assertions.assertTrue(commands.getAllValues().get(0).contains("add"));
        List<String> commit = commands.getAllValues().get(1);
        Assertions.assertTrue(commit.contains("commit"));
        Assertions.assertEquals("Snapshot subject\n\nTakeover-Started-By: alice",
                commit.get(commit.indexOf("-m") + 1));
        Assertions.assertTrue(commands.getAllValues().get(2).contains("rev-parse"));
    }

    @Test
    void snapshotCommitRejectsMissingMessageBeforeTouchingGit() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null);
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        RunBranchSyncService service = service(gitCommandRunner, paths);

        for (String message : new String[] {null, "   "}) {
            Assertions.assertThrows(
                    ValidationException.class,
                    () -> service.createHandoffSnapshotCommit(run, repository, message)
            );
        }
        Mockito.verifyNoInteractions(gitCommandRunner);
    }

    @ParameterizedTest
    @ValueSource(strings = {" M changed.txt\n", "?? added.txt\n"})
    void dirtyWorktreeIsDetectedWithOneStatusCall(String porcelain) throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null);
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(paths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId), Mockito.anyList(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class)
        )).thenReturn(new CommandResult(0, porcelain, "", "stdout", "stderr"));

        Assertions.assertTrue(service(gitCommandRunner, paths).hasUncommittedChanges(run, repository));
        ArgumentCaptor<List<String>> commands = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner, Mockito.times(1)).runGitCommand(
                Mockito.eq(runId), commands.capture(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class));
        Assertions.assertTrue(commands.getValue().containsAll(List.of("status", "--porcelain")));
    }

    @Test
    void cleanWorktreeIsDetectedWithOneStatusCall() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", Path.of("/workspace/main"), null, "main", "run/test", null);
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace"));
        Mockito.when(paths.resolveRunScopeRoot(Path.of("/workspace"))).thenReturn(Path.of("/workspace"));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId), Mockito.anyList(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class)
        )).thenReturn(new CommandResult(0, "", "", "stdout", "stderr"));

        Assertions.assertFalse(service(gitCommandRunner, paths).hasUncommittedChanges(run, repository));
        Mockito.verify(gitCommandRunner, Mockito.times(1)).runGitCommand(
                Mockito.eq(runId), Mockito.anyList(), Mockito.eq(repository.root()),
                Mockito.any(Path.class), Mockito.any(Path.class));
    }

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

    private String git(Path root, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IOException(String.join(" ", command) + ": " + output);
        }
        return output;
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
