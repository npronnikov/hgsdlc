package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.runtime.support.RunRepositoryWorkspaceFixture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GateApproveCommitServiceTest {

    @Test
    void rejectsControlCharactersInApproverBeforeEitherCommitPathRunsGit() {
        RunGitCommandRunner git = Mockito.mock(RunGitCommandRunner.class);
        GateApproveCommitService service = new GateApproveCommitService(git,
                Mockito.mock(RunWorkspacePaths.class), Mockito.mock(SettingsService.class), gitProperties(30),
                Mockito.mock(ProjectPublicationTemplateService.class), Mockito.mock(StepContextResolver.class),
                new ObjectMapper(), new InstructionTemplateRenderer(), RunRepositoryWorkspaceFixture.singleRepository(Mockito.mock(RunWorkspacePaths.class)));
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).projectId(UUID.randomUUID()).build();
        GateInstanceEntity gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(runId).build();
        var identity = new GateCommitIdentityResolver.ApprovalIdentity("runtime", "runtime@example.com",
                "runtime", "runtime@example.com", ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL);

        for (String login : List.of("legacy\nInjected-Trailer: yes", "legacy\rInjected-Trailer: yes", "legacy\u0000control")) {
            var single = assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                    () -> service.commitApprove(run, gate, null, login));
            assertTrue(single.getMessage().contains("Approver username"));
            var repository = assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                    () -> service.commitApproveRepositories(run, gate, null, login, identity));
            assertTrue(repository.getMessage().contains("Approver username"));
            var legacyRepository = assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                    () -> service.commitApproveRepositories(run, gate, null, login));
            assertTrue(legacyRepository.getMessage().contains("Approver username"));
        }
        Mockito.verifyNoInteractions(git);
    }

    @Test
    void legacyTechnicalCommitRejectsEmptyMockedRuntimeGitIdentityBeforeGitEffects() {
        RunGitCommandRunner git = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        SettingsService settings = Mockito.mock(SettingsService.class);
        var runtime = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settings.getRuntimeSettings()).thenReturn(runtime);
        Mockito.when(runtime.localGitUsername()).thenReturn("  ");
        Mockito.when(runtime.localGitEmail()).thenReturn("technical@example.com");
        GateApproveCommitService service = new GateApproveCommitService(git, paths, settings, gitProperties(30),
                Mockito.mock(ProjectPublicationTemplateService.class), Mockito.mock(StepContextResolver.class),
                new ObjectMapper(), new InstructionTemplateRenderer(), RunRepositoryWorkspaceFixture.singleRepository(paths));
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).projectId(UUID.randomUUID()).build();
        GateInstanceEntity gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(runId).build();
        var failure = assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> service.commitApproveRepositories(run, gate, "Looks good", "alice"));

        assertTrue(failure.getMessage().contains("Runtime local git identity is empty"));
        Mockito.verifyNoInteractions(git);
    }

    @Test
    void commitApproveUsesProjectHumanApprovalTemplate() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("demo-flow")
                .flowSnapshotJson("{}")
                .status(RunStatus.WAITING_GATE)
                .currentNodeId("approve-change")
                .featureRequest("Ship approval template")
                .workBranch("work/demo")
                .workspaceRoot("/workspace/project")
                .createdBy("author")
                .createdAt(Instant.now())
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approve-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();

        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);

        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace/project"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace/project"))).thenReturn(Path.of("/workspace/project/.hgsdlc"));
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(Path.of("/workspace/project"));
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("runtime");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("runtime@example.com");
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
        Mockito.when(stepContextResolver.resolve(Mockito.eq(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of("id", runId.toString(), "flow", "demo-flow"),
                "env", Map.of(),
                "step", Map.of()
        ));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId),
                Mockito.anyList(),
                Mockito.eq(Path.of("/workspace/project")),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        )).thenReturn(
                new CommandResult(0, "", "", "", ""),
                new CommandResult(0, "", "", "", ""),
                new CommandResult(0, "", "", "", ""),
                new CommandResult(0, "abc123\n", "", "", "")
        );
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.eq(runId), Mockito.anyList(),
                Mockito.eq(Path.of("/workspace/project")), Mockito.anyMap(), Mockito.anyInt(),
                Mockito.any(Path.class), Mockito.any(Path.class)))
                .thenReturn(new CommandResult(0, "", "", "", ""));

        GateApproveCommitService service = new GateApproveCommitService(
                gitCommandRunner,
                runWorkspacePaths,
                settingsService,
                gitProperties(30),
                templateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer()
        , RunRepositoryWorkspaceFixture.singleRepository(runWorkspacePaths));

        service.commitApprove(run, gate, "Looks good", "legacy-user");

        ArgumentCaptor<List<String>> commandCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner).runGitCommand(Mockito.eq(runId), commandCaptor.capture(),
                Mockito.eq(Path.of("/workspace/project")), Mockito.anyMap(), Mockito.anyInt(),
                Mockito.any(Path.class), Mockito.any(Path.class));
        String commitMessage = commandCaptor.getAllValues().stream()
                .filter(command -> command.contains("commit"))
                .filter(command -> command.contains("-m"))
                .map(command -> command.get(command.indexOf("-m") + 1))
                .findFirst()
                .orElseThrow();
        assertTrue(commitMessage.contains("approval(approve-change): demo-flow by legacy-user"));
        assertTrue(commitMessage.contains("Looks good"));
        assertTrue(commitMessage.lines().anyMatch((line) -> line.equals(
                "HGSDLC-Approval-Operation: " + runId + ":" + gateId + ":direct")));
    }

    @Test
    void commitApproveRepositoriesCreatesMarkerCommitForEveryRepository() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowSnapshotJson("{}")
                .featureRequest("Ship multirepo approval")
                .workBranch("work/demo")
                .workspaceRoot("/workspace/run")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approve-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        Path mainRoot = Path.of("/workspace/run/main");
        Path frontendRoot = Path.of("/workspace/run/frontend");

        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);

        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace/run"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace/run"))).thenReturn(Path.of("/workspace/run/.hgsdlc"));
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("runtime");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("runtime@example.com");
        Mockito.when(templateService.resolveEffectiveTemplates(projectId)).thenReturn(new ProjectPublicationTemplatesResult(
                projectId,
                "Commit ${run.id}",
                "Title ${run.id}",
                "Body ${run.id}",
                "approval(${gate.node_id})",
                "Takeover ${gate.id}",
                false,
                false,
                false,
                false,
                false
        ));
        Mockito.when(stepContextResolver.resolve(Mockito.eq(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of("id", runId.toString()),
                "env", Map.of(),
                "step", Map.of()
        ));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", mainRoot, "https://example.com/main.git", "main", "work/demo", null),
                new RunRepositoryWorkspace(runId, "frontend", frontendRoot, "https://example.com/frontend.git", "main", "work/demo", null)
        ));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId),
                Mockito.anyList(),
                Mockito.any(Path.class),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        )).thenAnswer(invocation -> {
            List<String> command = invocation.getArgument(1);
            Path workingDirectory = invocation.getArgument(2);
            if (command.contains("status")) {
                return new CommandResult(0, workingDirectory.equals(frontendRoot) ? "M src/App.jsx\n" : "", "", "", "");
            }
            if (command.contains("rev-parse")) {
                return new CommandResult(0, workingDirectory.equals(mainRoot) ? "main-sha\n" : "frontend-sha\n", "", "", "");
            }
            return new CommandResult(0, "", "", "", "");
        });
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.eq(runId), Mockito.anyList(),
                Mockito.any(Path.class), Mockito.anyMap(), Mockito.anyInt(),
                Mockito.any(Path.class), Mockito.any(Path.class)))
                .thenReturn(new CommandResult(0, "", "", "", ""));

        GateApproveCommitService service = new GateApproveCommitService(
                gitCommandRunner,
                runWorkspacePaths,
                settingsService,
                gitProperties(30),
                templateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer(),
                runRepositoryWorkspaceService
        );

        List<GateApproveCommitService.RepositoryCommitResult> results =
                service.commitApproveRepositories(run, gate, "Looks good", "alice");

        org.junit.jupiter.api.Assertions.assertEquals(List.of("committed_empty", "committed"),
                results.stream().map(GateApproveCommitService.RepositoryCommitResult::status).toList());
        org.junit.jupiter.api.Assertions.assertEquals("main-sha", results.get(0).commitSha());
        org.junit.jupiter.api.Assertions.assertEquals("frontend-sha", results.get(1).commitSha());
    }

    @Test
    void commitApproveRepositoriesCreatesEmptyCommitForEveryCleanRepository() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowSnapshotJson("{}")
                .featureRequest("Approve clean workspace")
                .workBranch("work/demo")
                .workspaceRoot("/workspace/run")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approve-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        Path mainRoot = Path.of("/workspace/run/main");
        Path frontendRoot = Path.of("/workspace/run/frontend");

        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);

        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/workspace/run"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/workspace/run"))).thenReturn(Path.of("/workspace/run/.hgsdlc"));
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("runtime");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("runtime@example.com");
        Mockito.when(templateService.resolveEffectiveTemplates(projectId)).thenReturn(new ProjectPublicationTemplatesResult(
                projectId,
                "Commit ${run.id}",
                "Title ${run.id}",
                "Body ${run.id}",
                "approval(${gate.node_id})",
                "Takeover ${gate.id}",
                false,
                false,
                false,
                false,
                false
        ));
        Mockito.when(stepContextResolver.resolve(Mockito.eq(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of("id", runId.toString()),
                "env", Map.of(),
                "step", Map.of()
        ));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", mainRoot, "https://example.com/main.git", "main", "work/demo", null),
                new RunRepositoryWorkspace(runId, "frontend", frontendRoot, "https://example.com/frontend.git", "main", "work/demo", null)
        ));
        Mockito.when(gitCommandRunner.runGitCommand(
                Mockito.eq(runId),
                Mockito.anyList(),
                Mockito.any(Path.class),
                Mockito.any(Path.class),
                Mockito.any(Path.class)
        )).thenAnswer(invocation -> {
            List<String> command = invocation.getArgument(1);
            Path workingDirectory = invocation.getArgument(2);
            if (command.contains("rev-parse")) {
                return new CommandResult(0, workingDirectory.equals(mainRoot) ? "main-sha\n" : "frontend-sha\n", "", "", "");
            }
            return new CommandResult(0, "", "", "", "");
        });
        Mockito.when(gitCommandRunner.runGitCommand(Mockito.eq(runId), Mockito.anyList(),
                Mockito.any(Path.class), Mockito.anyMap(), Mockito.anyInt(),
                Mockito.any(Path.class), Mockito.any(Path.class)))
                .thenReturn(new CommandResult(0, "", "", "", ""));

        GateApproveCommitService service = new GateApproveCommitService(
                gitCommandRunner,
                runWorkspacePaths,
                settingsService,
                gitProperties(30),
                templateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer(),
                runRepositoryWorkspaceService
        );

        List<GateApproveCommitService.RepositoryCommitResult> results =
                service.commitApproveRepositories(run, gate, "Looks good", "alice");

        org.junit.jupiter.api.Assertions.assertEquals(List.of("committed_empty", "committed_empty"),
                results.stream().map(GateApproveCommitService.RepositoryCommitResult::status).toList());
        org.junit.jupiter.api.Assertions.assertEquals("main-sha", results.get(0).commitSha());
        org.junit.jupiter.api.Assertions.assertEquals("frontend-sha", results.get(1).commitSha());

        ArgumentCaptor<List<String>> commandCaptor = ArgumentCaptor.forClass(List.class);
        Mockito.verify(gitCommandRunner, Mockito.times(2)).runGitCommand(Mockito.eq(runId),
                commandCaptor.capture(), Mockito.any(Path.class), Mockito.anyMap(), Mockito.anyInt(),
                Mockito.any(Path.class), Mockito.any(Path.class));
        org.junit.jupiter.api.Assertions.assertEquals(
                2,
                commandCaptor.getAllValues().stream()
                        .filter(command -> command.contains("commit") && command.contains("--allow-empty"))
                        .count()
        );
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
