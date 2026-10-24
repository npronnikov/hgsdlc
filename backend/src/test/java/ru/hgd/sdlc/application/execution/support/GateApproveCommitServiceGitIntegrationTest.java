package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

class GateApproveCommitServiceGitIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void controlCharactersInApproverNeverReachGitOrCommitMessage() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        String baseline = git(repository, "rev-parse", "HEAD");
        String originalConfig = git(repository, "config", "user.name");
        var identity = new GateCommitIdentityResolver.ApprovalIdentity("runtime", "runtime@example.com",
                "runtime", "runtime@example.com", ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL);

        for (String login : List.of("legacy\nInjected-Trailer: yes", "legacy\rInjected-Trailer: yes")) {
            Assertions.assertThrows(ValidationException.class,
                    () -> fixture.service().commitApprove(fixture.run(), fixture.gate(), null, login));
            Assertions.assertThrows(ValidationException.class,
                    () -> fixture.service().commitApproveRepositories(
                            fixture.run(), fixture.gate(), null, login, identity));
            Assertions.assertThrows(ValidationException.class,
                    () -> fixture.service().commitApproveRepositories(
                            fixture.run(), fixture.gate(), null, login));
        }
        Assertions.assertEquals(baseline, git(repository, "rev-parse", "HEAD"));
        Assertions.assertEquals(originalConfig, git(repository, "config", "user.name"));
    }

    @Test
    void databaseRollbackThenRetryReusesOneRealApprovalCommit() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        String remoteHeadBeforeApproval = git(repository, "rev-parse", "HEAD").trim();
        UUID takeoverSessionId = UUID.randomUUID();
        Fixture fixture = fixture(List.of(repository), takeoverSessionId);

        Assertions.assertThrows(SimulatedDatabaseFailure.class, () -> {
            fixture.service().commitApproveRepositories(
                    fixture.run(), fixture.gate(), "Looks good", "alice");
            throw new SimulatedDatabaseFailure();
        });
        String firstApprovalSha = git(repository, "rev-parse", "HEAD").trim();

        List<GateApproveCommitService.RepositoryCommitResult> retried =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice");

        Assertions.assertEquals(firstApprovalSha, retried.getFirst().commitSha());
        Assertions.assertEquals("reused", retried.getFirst().status());
        Assertions.assertEquals("2", git(repository, "rev-list", "--count", "HEAD").trim());
        RunRepositoryWorkspace workspace = new RunRepositoryWorkspace(
                fixture.run().getId(), "main", repository, null, "main", "work/demo", null);
        Assertions.assertEquals(
                Optional.of(firstApprovalSha),
                fixture.service().reusableApprovalHeadOnBase(
                        fixture.run(), fixture.gate(), workspace, remoteHeadBeforeApproval)
        );
        Assertions.assertTrue(fixture.service().reusableApprovalHeadOnBase(
                fixture.run(), fixture.gate(), workspace, "0000000000000000000000000000000000000000").isEmpty());
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", "HEAD")
                .lines()
                .anyMatch((line) -> line.equals("HGSDLC-Approval-Operation: " + fixture.operationMarker())));
    }

    @Test
    void partialMultiRepositoryFailureRetriesWithoutDuplicateApprovalCommits() throws Exception {
        Path mainRepository = initializeRepository(tempDir.resolve("main"));
        Path frontendRepository = initializeRepository(tempDir.resolve("frontend"));
        UUID takeoverSessionId = UUID.randomUUID();
        AtomicBoolean failFrontendCommitOnce = new AtomicBoolean(true);
        Fixture fixture = fixture(
                List.of(mainRepository, frontendRepository),
                takeoverSessionId,
                (delegate) -> (request) -> {
                    if (request.workingDirectory().equals(frontendRepository)
                            && request.command().size() > 1
                            && "commit".equals(request.command().get(1))
                            && failFrontendCommitOnce.compareAndSet(true, false)) {
                        return new ProcessExecutionPort.ProcessExecutionResult(
                                1,
                                "",
                                "simulated repository commit failure",
                                request.stdoutPath().toString(),
                                request.stderrPath().toString()
                        );
                    }
                    return delegate.execute(request);
                }
        );

        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice"));
        String firstRepositoryApprovalSha = git(mainRepository, "rev-parse", "HEAD").trim();
        Assertions.assertEquals("2", git(mainRepository, "rev-list", "--count", "HEAD").trim());
        Assertions.assertEquals("1", git(frontendRepository, "rev-list", "--count", "HEAD").trim());

        List<GateApproveCommitService.RepositoryCommitResult> retried =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice");

        Assertions.assertEquals(List.of("reused", "committed_empty"),
                retried.stream().map(GateApproveCommitService.RepositoryCommitResult::status).toList());
        Assertions.assertEquals(firstRepositoryApprovalSha, retried.getFirst().commitSha());
        Assertions.assertEquals(git(frontendRepository, "rev-parse", "HEAD").trim(), retried.get(1).commitSha());
        Assertions.assertEquals("2", git(mainRepository, "rev-list", "--count", "HEAD").trim());
        Assertions.assertEquals("2", git(frontendRepository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void mismatchedSessionAndNewWorkspaceChangesCreateNewApprovalCommits() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        String firstSha = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "First approval", "alice").getFirst().commitSha();

        UUID nextSessionId = UUID.randomUUID();
        fixture.gate().setPayloadJson(new ObjectMapper().writeValueAsString(Map.of(
                "takeover_session_id", nextSessionId.toString()
        )));
        GateApproveCommitService.RepositoryCommitResult nextSession =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Second approval", "alice").getFirst();

        Assertions.assertEquals("committed_empty", nextSession.status());
        Assertions.assertNotEquals(firstSha, nextSession.commitSha());
        Assertions.assertEquals("3", git(repository, "rev-list", "--count", "HEAD").trim());

        Files.writeString(repository.resolve("change.txt"), "new work\n", StandardCharsets.UTF_8);
        GateApproveCommitService.RepositoryCommitResult changedWorkspace =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Second approval", "alice").getFirst();

        Assertions.assertEquals("committed", changedWorkspace.status());
        Assertions.assertNotEquals(nextSession.commitSha(), changedWorkspace.commitSha());
        Assertions.assertEquals("4", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void trailerSubstringDoesNotReuseCurrentHead() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice");
        git(repository, "commit", "--allow-empty", "-m",
                "misleading marker\n\nHGSDLC-Approval-Operation: prefix-" + fixture.operationMarker());
        String misleadingHead = git(repository, "rev-parse", "HEAD").trim();

        GateApproveCommitService.RepositoryCommitResult result =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice").getFirst();

        Assertions.assertEquals("committed_empty", result.status());
        Assertions.assertNotEquals(misleadingHead, result.commitSha());
        Assertions.assertEquals("4", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void takeoverApprovalRequiresCanonicalUuidSessionMarker() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());

        fixture.gate().setPayloadJson("{}");
        ValidationException missing = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice")
        );
        Assertions.assertEquals("Gate takeover session id is required for approval commit", missing.getMessage());

        fixture.gate().setPayloadJson("{\"takeover_session_id\":\"not-a-uuid\"}");
        ValidationException malformed = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice")
        );
        Assertions.assertEquals("Gate takeover session id is invalid", malformed.getMessage());

        fixture.gate().setPayloadJson("{\"takeover_session_id\":\"1-1-1-1-1\"}");
        ValidationException nonCanonical = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice")
        );
        Assertions.assertEquals("Gate takeover session id is invalid", nonCanonical.getMessage());
        Assertions.assertEquals("1", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void legacyRepositoryRootIgnoresRuntimeLogsWhenReusingApprovalHead() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("legacy-run-root"));
        Fixture fixture = fixture(
                List.of(repository),
                UUID.randomUUID(),
                Function.identity(),
                repository
        );
        String firstSha = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice").getFirst().commitSha();

        GateApproveCommitService.RepositoryCommitResult retried =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice").getFirst();

        Assertions.assertEquals("reused", retried.status());
        Assertions.assertEquals(firstSha, retried.commitSha());
        Assertions.assertEquals("2", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    private Fixture fixture(List<Path> repositoryRoots, UUID takeoverSessionId) throws Exception {
        return fixture(repositoryRoots, takeoverSessionId, Function.identity());
    }

    private Fixture fixture(
            List<Path> repositoryRoots,
            UUID takeoverSessionId,
            Function<ProcessExecutionPort, ProcessExecutionPort> processDecorator
    ) throws Exception {
        return fixture(repositoryRoots, takeoverSessionId, processDecorator, null);
    }

    private Fixture fixture(
            List<Path> repositoryRoots,
            UUID takeoverSessionId,
            Function<ProcessExecutionPort, ProcessExecutionPort> processDecorator,
            Path runRootOverride
    ) throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        Path runRoot = runRootOverride == null ? tempDir.resolve("run-" + runId) : runRootOverride;
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowSnapshotJson("{}")
                .status(RunStatus.HUMAN_TAKEOVER)
                .currentNodeId("approve-change")
                .featureRequest("Ship idempotent approval")
                .workBranch("work/demo")
                .workspaceRoot(runRoot.toString())
                .createdBy("author")
                .createdAt(Instant.now())
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approve-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(new ObjectMapper().writeValueAsString(Map.of(
                        "takeover_session_id", takeoverSessionId.toString()
                )))
                .openedAt(Instant.now())
                .build();

        SettingsService settingsService = Mockito.mock(SettingsService.class);
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(10);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("runtime");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("runtime@example.com");

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        ProcessExecutionPort processExecutionPort = processDecorator.apply(
                new DefaultProcessExecutionAdapter(runRepository));
        RunGitCommandRunner gitCommandRunner = new RunGitCommandRunner(
                processExecutionPort,
                settingsService
        );
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(runRoot)).thenReturn(runRoot.resolve(".hgsdlc"));
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(repositoryRoots.getFirst());

        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        Mockito.when(templateService.resolveEffectiveTemplates(projectId)).thenReturn(new ProjectPublicationTemplatesResult(
                projectId,
                "Commit ${run.id}",
                "Title ${run.id}",
                "Body ${run.id}",
                "approval(${gate.node_id}): ${run.flow} by ${approver.username}\n\n${gate.comment}",
                "Takeover ${gate.id}",
                false,
                false,
                false,
                false,
                false
        ));
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);
        Mockito.when(stepContextResolver.resolve(Mockito.eq(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of("id", runId.toString(), "flow", "demo-flow"),
                "env", Map.of(),
                "step", Map.of()
        ));
        RunRepositoryWorkspaceService workspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        List<RunRepositoryWorkspace> repositories = java.util.stream.IntStream.range(0, repositoryRoots.size())
                .mapToObj((index) -> new RunRepositoryWorkspace(
                        runId,
                        index == 0 ? "main" : "repo-" + index,
                        repositoryRoots.get(index),
                        null,
                        "main",
                        "work/demo",
                        null
                ))
                .toList();
        Mockito.when(workspaceService.repositoriesForRun(run)).thenReturn(repositories);

        GateApproveCommitService service = new GateApproveCommitService(
                gitCommandRunner,
                runWorkspacePaths,
                settingsService,
                templateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer(),
                workspaceService
        );
        return new Fixture(
                service,
                run,
                gate,
                runId + ":" + gateId + ":" + takeoverSessionId
        );
    }

    private Path initializeRepository(Path repository) throws Exception {
        Files.createDirectories(repository);
        git(repository, "init", "-b", "main");
        git(repository, "config", "user.name", "fixture");
        git(repository, "config", "user.email", "fixture@example.com");
        Files.writeString(repository.resolve("README.md"), "initial\n", StandardCharsets.UTF_8);
        git(repository, "add", "README.md");
        git(repository, "commit", "-m", "initial");
        return repository;
    }

    private String git(Path repository, String... arguments) throws Exception {
        List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
                .directory(repository.toFile())
                .redirectErrorStream(true)
                .start();
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (process.waitFor() != 0) {
            throw new IOException("Git command failed: " + String.join(" ", command) + "\n" + output);
        }
        return output;
    }

    private record Fixture(
            GateApproveCommitService service,
            RunEntity run,
            GateInstanceEntity gate,
            String operationMarker
    ) {
    }

    private static final class SimulatedDatabaseFailure extends RuntimeException {
    }
}
