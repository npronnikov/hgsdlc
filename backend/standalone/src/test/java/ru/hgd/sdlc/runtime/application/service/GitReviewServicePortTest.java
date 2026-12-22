package ru.hgd.sdlc.runtime.application.service;

import ru.hgd.sdlc.runtime.support.RunRepositoryWorkspaceFixture;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;

class GitReviewServicePortTest {

    @Test
    void collectGateChangesAllowsGlobalAdminForDefaultTeamMemberGate() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tREADME.md\n",
                        "",
                        "tracked.out",
                        "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "2\t1\tREADME.md\n",
                        "",
                        "numstat.out",
                        "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "",
                        "",
                        "untracked.out",
                        "untracked.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        Assertions.assertEquals(1, result.filesChanged());
        Assertions.assertEquals("README.md", result.gitChanges().get(0).path());
    }

    @Test
    void collectGateChangesNoLongerExcludesRuntimeInternalHgsdlcPaths() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        // tracked name-status: реальный файл + внутренний .hgsdlc-снапшот ноды
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tdocs/demo/diagram.mmd\n"
                                + "A\t.hgsdlc/nodes/human-input-review/attempt-1/docs/demo/diagram.mmd\n",
                        "", "tracked.out", "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "5\t0\tdocs/demo/diagram.mmd\n"
                                + "144\t0\t.hgsdlc/nodes/human-input-review/attempt-1/docs/demo/diagram.mmd\n",
                        "", "numstat.out", "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0, "", "", "untracked.out", "untracked.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        // .hgsdlc/** — приватная директория рантайма; она по-прежнему исключается из КОММИТОВ, но
        // с этой задачи display != commit: список изменений гейта её больше не скрывает.
        Assertions.assertEquals(2, result.filesChanged());
        Assertions.assertTrue(
                result.gitChanges().stream().anyMatch((c) -> c.path().equals("docs/demo/diagram.mmd")),
                "real workspace file must still appear in gate changes");
        Assertions.assertTrue(
                result.gitChanges().stream().anyMatch(
                        (c) -> c.path().equals(".hgsdlc/nodes/human-input-review/attempt-1/docs/demo/diagram.mmd")),
                "runtime .hgsdlc paths must now be visible in gate changes (display != commit)");
    }

    @Test
    void collectGateChangesExcludesGateAskRuntimePaths() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tdocs/review.md\n"
                                + "A\t.hgsdlc/ask/" + gateId + "/question.prompt.md\n"
                                + "A\t.hgsdlc/ask/" + gateId + "/question.stdout.log\n",
                        "", "tracked.out", "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "3\t1\tdocs/review.md\n"
                                + "20\t0\t.hgsdlc/ask/" + gateId + "/question.prompt.md\n"
                                + "5\t0\t.hgsdlc/ask/" + gateId + "/question.stdout.log\n",
                        "", "numstat.out", "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0, "", "", "untracked.out", "untracked.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        Assertions.assertEquals(1, result.filesChanged());
        Assertions.assertEquals(List.of("docs/review.md"), result.gitChanges().stream().map(change -> change.path()).toList());
    }

    @Test
    void collectGateChangesExcludesOnlyCurrentHumanInputEditableArtifactsFromChanges() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String editablePath = ".hgsdlc/nodes/human-answer-questions/attempt-1/questions.md";
        String siblingProducedPath = ".hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md";
        String payloadJson = objectMapper.writeValueAsString(Map.of(
                "human_input_artifacts", List.of(Map.of(
                        "artifact_key", "questions",
                        "workspace_path", editablePath,
                        "required", true
                ))
        ));
        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "human-answer-questions"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("human-answer-questions")
                .gateKind(GateKind.HUMAN_INPUT)
                .status(GateStatus.AWAITING_INPUT)
                .payloadJson(payloadJson)
                .openedAt(Instant.now())
                .build();
        User reviewer = User.builder()
                .id(UUID.randomUUID())
                .username("reviewer")
                .displayName("Reviewer")
                .role(Role.TEAM_MEMBER)
                .roles(Set.of(Role.TEAM_MEMBER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\t.gitignore\n",
                        "",
                        "tracked.out",
                        "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "8\t0\t.gitignore\n",
                        "",
                        "numstat.out",
                        "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        editablePath + "\n" + siblingProducedPath + "\n",
                        "",
                        "untracked.out",
                        "untracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        1,
                        "114\t0\t" + editablePath + "\n",
                        "",
                        "untracked-numstat-1.out",
                        "untracked-numstat-1.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        1,
                        "114\t0\t" + siblingProducedPath + "\n",
                        "",
                        "untracked-numstat-2.out",
                        "untracked-numstat-2.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, reviewer);

        Assertions.assertEquals(2, result.filesChanged());
        Assertions.assertTrue(result.gitChanges().stream().anyMatch((c) -> ".gitignore".equals(c.path())));
        Assertions.assertTrue(result.gitChanges().stream().anyMatch((c) -> siblingProducedPath.equals(c.path())));
        Assertions.assertFalse(result.gitChanges().stream().anyMatch((c) -> editablePath.equals(c.path())));
    }

    @Test
    void collectGateChangesUsesGitAndWorkspacePorts() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User reviewer = User.builder()
                .id(UUID.randomUUID())
                .username("reviewer")
                .displayName("Reviewer")
                .role(Role.TECH_APPROVER)
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tREADME.md\n",
                        "",
                        "tracked.out",
                        "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "2\t1\tREADME.md\n",
                        "",
                        "numstat.out",
                        "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "",
                        "",
                        "untracked.out",
                        "untracked.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, reviewer);

        Assertions.assertEquals(1, result.filesChanged());
        Assertions.assertEquals(2, result.addedLines());
        Assertions.assertEquals(1, result.removedLines());
        Assertions.assertEquals("README.md", result.gitChanges().get(0).path());
        Assertions.assertEquals("modified", result.gitChanges().get(0).status());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProcessExecutionPort.ProcessExecutionRequest> captor =
                ArgumentCaptor.forClass(ProcessExecutionPort.ProcessExecutionRequest.class);
        Mockito.verify(processExecutionPort, Mockito.times(3)).execute(captor.capture());
        List<ProcessExecutionPort.ProcessExecutionRequest> requests = captor.getAllValues();
        Assertions.assertEquals(
                List.of("git", "diff", "--name-status", "--find-renames", "HEAD", "--"),
                requests.get(0).command()
        );
        Assertions.assertEquals(
                List.of("git", "diff", "--numstat", "--find-renames", "HEAD", "--"),
                requests.get(1).command()
        );
        Assertions.assertEquals(
                List.of("git", "ls-files", "--others", "--exclude-standard"),
                requests.get(2).command()
        );
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void collectGateChangesExcludesAgentFilesOnlyAtRunRoot(boolean nestedRepository) throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        var paths = new RunWorkspacePaths(settingsService, workspaceFs);
        var repositories = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                paths,
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                paths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort, repositories, null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "coding_agent", "gigacode",
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        var root = nestedRepository ? paths.resolveProjectRoot(run) : paths.resolveRunWorkspaceRoot(run);
        Mockito.when(repositories.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", root, null, null, null, null)));
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User reviewer = User.builder()
                .id(UUID.randomUUID())
                .username("reviewer")
                .displayName("Reviewer")
                .role(Role.TECH_APPROVER)
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "D\t.gigacode/skills/legacy/SKILL.md\nM\tREADME.md\n",
                        "",
                        "tracked.out",
                        "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "1\t0\tREADME.md\n",
                        "",
                        "numstat.out",
                        "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "",
                        "",
                        "untracked.out",
                        "untracked.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, reviewer);

        Assertions.assertEquals(nestedRepository ? 2 : 1, result.filesChanged());
        if (nestedRepository) {
            Assertions.assertEquals("main/.gigacode/skills/legacy/SKILL.md", result.gitChanges().getFirst().workspacePath());
            Assertions.assertEquals("deleted", result.gitChanges().getFirst().status());
        }
        Assertions.assertEquals("README.md", result.gitChanges().getLast().path());
        Assertions.assertEquals("modified", result.gitChanges().getLast().status());
    }

    @Test
    void focusFilePathIsRunScopeProducedArtifactWhenPresent() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        String workspaceRoot = "/tmp/runtime-review-" + runId;
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(workspaceRoot)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User reviewer = User.builder()
                .id(UUID.randomUUID())
                .username("reviewer")
                .displayName("Reviewer")
                .role(Role.TECH_APPROVER)
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        ArtifactVersionEntity summaryArtifact = ArtifactVersionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("implement-change")
                .artifactKey("summary")
                .path(workspaceRoot + "/summary.md")
                .scope(ArtifactScope.RUN)
                .kind(ArtifactKind.PRODUCED)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of(summaryArtifact));
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tREADME.md\n",
                        "",
                        "tracked.out",
                        "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "1\t0\tREADME.md\n",
                        "",
                        "numstat.out",
                        "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "summary.md\n",
                        "",
                        "untracked.out",
                        "untracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        1,
                        "2\t0\tsummary.md\n",
                        "",
                        "untracked-numstat.out",
                        "untracked-numstat.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, reviewer);

        Assertions.assertEquals("README.md", result.focusFilePath());
    }

    @Test
    void focusFilePathFallsBackToFirstModifiedWhenNoRunScopeArtifact() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        WorkspaceRootProvider settingsService = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths producedArtifactPaths =
                Mockito.mock(ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunGitReviewCore gitReviewCore = new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                new RunWorkspacePaths(settingsService, workspaceFs),
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                workspacePort
        , RunRepositoryWorkspaceFixture.singleRepository(new RunWorkspacePaths(settingsService, workspaceFs)), null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        String flowSnapshotJson = objectMapper.writeValueAsString(Map.of(
                "nodes", List.of(Map.of("id", "review-node"))
        ));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson(flowSnapshotJson)
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .build();
        User reviewer = User.builder()
                .id(UUID.randomUUID())
                .username("reviewer")
                .displayName("Reviewer")
                .role(Role.TECH_APPROVER)
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "A\tadded-file.txt\nM\tREADME.md\n",
                        "",
                        "tracked.out",
                        "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "3\t0\tadded-file.txt\n1\t0\tREADME.md\n",
                        "",
                        "numstat.out",
                        "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "",
                        "",
                        "untracked.out",
                        "untracked.err"
                ));

        GateChangesResult result = service.collectGateChanges(gateId, reviewer);

        Assertions.assertEquals("README.md", result.focusFilePath());
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
