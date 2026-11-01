package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class GitReviewServiceRunScopeDiffTest {

    @TempDir
    Path tempDir;

    @ParameterizedTest
    @ValueSource(strings = {"question body", ""})
    void buildGateDiffReadsHumanInputArtifactAbsentFromRunScopeChanges(String content) throws Exception {
        Assumptions.assumeTrue(supportsNativeOpenAt());
        String path = ".hgsdlc/nodes/human-clarify-feature/attempt-1/feature-intent.md";
        TestFixture fixture = fixture(Map.of(
                "human_input_artifacts", List.of(Map.of("workspace_path", path)),
                "run_scope_changes", List.of()
        ), GateStatus.AWAITING_DECISION, List.of(), GateKind.HUMAN_INPUT);
        Path file = fixture.runRoot.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);

        GateDiffResult result = fixture.service.buildGateDiff(fixture.gateId, path, null, fixture.admin);

        Assertions.assertEquals(content, result.modifiedContent());
        Assertions.assertFalse(result.deleted());
        Assertions.assertFalse(result.binary());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            ".hgsdlc/nodes/review-node/attempt-1/other.md",
            "nodes/review-node/attempt-1/questions.md"
    })
    void buildGateDiffDoesNotAuthorizeUnlistedRunScopeFileThroughHumanInputArtifact(String declaredPath) throws Exception {
        String path = ".hgsdlc/nodes/review-node/attempt-1/questions.md";
        TestFixture fixture = fixture(Map.of(
                "human_input_artifacts", List.of(Map.of("workspace_path", declaredPath))
        ), GateStatus.AWAITING_DECISION, List.of(), GateKind.HUMAN_INPUT);
        Path file = fixture.runRoot.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not authorized");

        Assertions.assertThrows(NotFoundException.class,
                () -> fixture.service.buildGateDiff(fixture.gateId, path, null, fixture.admin));
    }

    @Test
    void buildGateDiffDoesNotUseHumanInputArtifactsForApprovalGate() throws Exception {
        String path = ".hgsdlc/nodes/review-node/attempt-1/questions.md";
        TestFixture fixture = fixture(Map.of(
                "human_input_artifacts", List.of(Map.of("workspace_path", path))
        ));
        Path file = fixture.runRoot.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "not authorized");

        Assertions.assertThrows(NotFoundException.class,
                () -> fixture.service.buildGateDiff(fixture.gateId, path, null, fixture.admin));
    }

    @Test
    void buildGateDiffStillRejectsMissingHumanInputArtifact() throws Exception {
        String path = ".hgsdlc/nodes/review-node/attempt-1/questions.md";
        TestFixture fixture = fixture(Map.of(
                "human_input_artifacts", List.of(Map.of("workspace_path", path))
        ), GateStatus.AWAITING_DECISION, List.of(), GateKind.HUMAN_INPUT);

        Assertions.assertThrows(NotFoundException.class,
                () -> fixture.service.buildGateDiff(fixture.gateId, path, null, fixture.admin));
    }

    @Test
    void buildGateDiffReadsRunScopeArtifactWithoutGitDiff() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.spy(new DefaultWorkspaceAdapter());
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        ProducedArtifactPaths producedArtifactPaths = Mockito.mock(ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunWorkspacePaths paths = new RunWorkspacePaths(settingsService, workspaceFs);
        RunGitReviewCore core = new RunGitReviewCore(
                gitProperties(30),
                paths,
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateRepository,
                objectMapper,
                paths,
                Mockito.mock(RunBranchSyncService.class),
                artifactRepository,
                core,
                workspacePort
        , null, null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        Path runRoot = tempDir.resolve("run");
        Path report = runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "report body");
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(runRoot.toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .payloadJson(objectMapper.writeValueAsString(Map.of(
                        "run_scope_changes", List.of(runScopeEntry(
                                "nodes/ai/attempt-1/report.md", 11L, "listed"
                        ))
                )))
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
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));

        GateDiffResult result = service.buildGateDiff(
                gateId,
                ".hgsdlc/nodes/ai/attempt-1/report.md",
                null,
                admin
        );

        Assertions.assertEquals(".hgsdlc/nodes/ai/attempt-1/report.md", result.path());
        Assertions.assertEquals("", result.patch());
        Assertions.assertEquals("report body", result.modifiedContent());
        Assertions.assertFalse(result.binary());
        Assertions.assertFalse(result.tooLarge());
        Mockito.verifyNoInteractions(processExecutionPort);
    }

    @Test
    void localTakeoverChangesCountRunScopeFilesWhenGitDiffIsEmpty() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        RunGitReviewCore core = Mockito.mock(RunGitReviewCore.class);
        RunScopeSnapshotService runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        RunWorkspacePaths paths = new RunWorkspacePaths(settingsService, workspaceFs);
        GitReviewService service = new GitReviewService(
                runRepository,
                gateRepository,
                objectMapper,
                paths,
                Mockito.mock(RunBranchSyncService.class),
                artifactRepository,
                core,
                workspacePort,
                null,
                runScopeSnapshotService
        ,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(tempDir.resolve("run-" + runId).toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(objectMapper.writeValueAsString(Map.of(
                        "takeover_branch", "run/" + runId,
                        "takeover_base_head_sha", "base-sha",
                        "takeover_remote_name", "origin",
                        "takeover_mode", "local",
                        "takeover_run_scope_baseline", List.of(Map.of(
                                "path", "nodes/review-node/attempt-1/report.md",
                                "status", "present",
                                "size_bytes", 6L,
                                "checksum", "checksum-before"
                        ))
                )))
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
        RunScopeChangeEntry runScopeChange = new RunScopeChangeEntry(
                "nodes/review-node/attempt-1/report.md",
                "present",
                6L,
                "checksum-after"
        );
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(core.listChanges(
                Mockito.eq(run),
                Mockito.<RunRepositoryWorkspace>any(),
                Mockito.<RunGitReviewCore.DiffBase>any()
        )).thenReturn(List.of());
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(List.of(runScopeChange));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        Assertions.assertEquals(1, result.filesChanged());
        Assertions.assertEquals("Review local takeover changes", result.statusLabel());
        Assertions.assertEquals(".hgsdlc/nodes/review-node/attempt-1/report.md", result.focusFilePath());
    }

    @Test
    void localTakeoverChangesIgnoreUnchangedRunScopeBaselineAndGitHgsdlcEntries() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        RunGitReviewCore core = Mockito.mock(RunGitReviewCore.class);
        RunScopeSnapshotService runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        RunWorkspacePaths paths = new RunWorkspacePaths(settingsService, workspaceFs);
        GitReviewService service = new GitReviewService(
                runRepository,
                gateRepository,
                objectMapper,
                paths,
                Mockito.mock(RunBranchSyncService.class),
                artifactRepository,
                core,
                workspacePort,
                null,
                runScopeSnapshotService
        ,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(tempDir.resolve("run-" + runId).toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        Map<String, Object> baselineEntry = Map.of(
                "path", "nodes/review-node/attempt-1/report.md",
                "status", "present",
                "size_bytes", 6L,
                "checksum", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        );
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(objectMapper.writeValueAsString(Map.of(
                        "takeover_branch", "run/" + runId,
                        "takeover_base_head_sha", "base-sha",
                        "takeover_remote_name", "origin",
                        "takeover_mode", "local",
                        "takeover_run_scope_baseline", List.of(baselineEntry)
                )))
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
        RunScopeChangeEntry unchanged = new RunScopeChangeEntry(
                "nodes/review-node/attempt-1/report.md",
                "present",
                6L,
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        );
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(core.listChanges(
                Mockito.eq(run),
                Mockito.<RunRepositoryWorkspace>any(),
                Mockito.<RunGitReviewCore.DiffBase>any()
        )).thenReturn(List.of(new ru.hgd.sdlc.application.execution.result.GitChangeEntry(
                ".hgsdlc/nodes/review-node/attempt-1/report.md",
                "modified",
                1,
                0,
                false,
                false
        )));
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(List.of(unchanged));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        Assertions.assertEquals(0, result.filesChanged());
        Assertions.assertEquals("Diff is empty for now", result.statusLabel());
        Assertions.assertTrue(result.gitChanges().isEmpty());
        Assertions.assertTrue(result.repositories().isEmpty());
        Assertions.assertTrue(result.runScopeChanges().isEmpty());
        Assertions.assertNull(result.focusFilePath());
    }

    @Test
    void returnedTakeoverGateRefreshesCumulativeRunScopeChanges() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore core = Mockito.mock(RunGitReviewCore.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunScopeSnapshotService runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        GitReviewService service = new GitReviewService(
                runRepository,
                gateRepository,
                objectMapper,
                paths,
                runBranchSyncService,
                artifactRepository,
                core,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService,
                runScopeSnapshotService
        ,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(tempDir.resolve("run-" + runId).toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        String reviewBaseHeadSha = "1111111111111111111111111111111111111111";
        Map<String, Object> gateOpenSpec = Map.of(
                "path", "nodes/review-node/attempt-1/spec.md",
                "status", "present",
                "size_bytes", 10L,
                "checksum", "spec-at-gate-open"
        );
        Map<String, Object> gateOpenRemoved = Map.of(
                "path", "nodes/review-node/attempt-1/removed.md",
                "status", "present",
                "size_bytes", 12L,
                "checksum", "removed-at-gate-open"
        );
        Map<String, Object> unchangedOlderGateArtifact = Map.of(
                "path", "nodes/older-gate/attempt-1/artifact.md",
                "status", "present",
                "size_bytes", 8L,
                "checksum", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        );
        Map<String, Object> takeoverOnlyBaseline = Map.of(
                "path", "nodes/review-node/attempt-1/takeover-only.md",
                "status", "present",
                "size_bytes", 14L,
                "checksum", "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
        );
        Map<String, Object> duplicateBaselineFirst = Map.of(
                "path", ".hgsdlc\\nodes\\review-node\\attempt-1\\baseline-duplicate.md",
                "status", "present",
                "size_bytes", 18L,
                "checksum", "baseline-duplicate-current"
        );
        Map<String, Object> duplicateBaselineLatest = Map.of(
                "path", "nodes/review-node/attempt-1/baseline-duplicate.md",
                "status", "present",
                "size_bytes", 20L,
                "checksum", "baseline-duplicate-latest"
        );
        Map<String, Object> currentOrderBaseline = Map.of(
                "path", "nodes/review-node/attempt-1/current-order.md",
                "status", "present",
                "size_bytes", 11L,
                "checksum", "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
        );
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .payloadJson(objectMapper.writeValueAsString(Map.of(
                        "takeover_completion_mode", "return_to_gate",
                        "takeover_completed_at", "2026-08-28T12:00:00Z",
                        "review_base_head_shas", Map.of("main", reviewBaseHeadSha),
                        "run_scope_changes", List.of(gateOpenSpec, gateOpenRemoved),
                        "takeover_run_scope_baseline", List.of(
                                gateOpenSpec,
                                gateOpenRemoved,
                                unchangedOlderGateArtifact,
                                takeoverOnlyBaseline,
                                duplicateBaselineFirst,
                                duplicateBaselineLatest,
                                currentOrderBaseline
                        )
                )))
                .openedAt(Instant.parse("2026-08-28T11:00:00Z"))
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                tempDir.resolve("main"),
                null,
                "main",
                "run/test",
                null
        );
        List<RunScopeChangeEntry> currentRunScope = List.of(
                new RunScopeChangeEntry(
                        "nodes/review-node/attempt-1/spec.md",
                        "present",
                        19L,
                        "spec-current"
                ),
                new RunScopeChangeEntry(
                        "nodes/review-node/attempt-1/notes.md",
                        "present",
                        9L,
                        "notes-current"
                ),
                new RunScopeChangeEntry(
                        "nodes/older-gate/attempt-1/artifact.md",
                        "present",
                        8L,
                        "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                ),
                new RunScopeChangeEntry(
                        ".hgsdlc\\nodes\\review-node\\attempt-1\\takeover-only.md",
                        "present",
                        14L,
                        "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
                ),
                new RunScopeChangeEntry(
                        "nodes/review-node/attempt-1/takeover-only.md",
                        "present",
                        23L,
                        "takeover-only-current"
                ),
                new RunScopeChangeEntry(
                        "nodes/review-node/attempt-1/baseline-duplicate.md",
                        "present",
                        18L,
                        "baseline-duplicate-current"
                ),
                new RunScopeChangeEntry(
                        "nodes/review-node/attempt-1/current-order.md",
                        "present",
                        22L,
                        "current-order-changed-first"
                ),
                new RunScopeChangeEntry(
                        ".hgsdlc\\nodes\\review-node\\attempt-1\\current-order.md",
                        "present",
                        11L,
                        "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
                ),
                new RunScopeChangeEntry("../escape.md", "present", 1L, "invalid-traversal"),
                new RunScopeChangeEntry(" ", "present", 1L, "invalid-empty"),
                new RunScopeChangeEntry("/absolute.md", "present", 1L, "invalid-absolute")
        );
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        Mockito.when(runBranchSyncService.isCommitObjectId(run, repository, reviewBaseHeadSha)).thenReturn(true);
        Mockito.when(core.listChanges(
                run,
                repository,
                new RunGitReviewCore.WorkingTreeBase(reviewBaseHeadSha)
        )).thenReturn(List.of(new ru.hgd.sdlc.application.execution.result.GitChangeEntry(
                ".hgsdlc/nodes/review-node/attempt-1/spec.md",
                "modified",
                3,
                1,
                false,
                false
        )));
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(currentRunScope);

        GateChangesResult result = service.collectGateChanges(gateId, admin());

        Assertions.assertEquals(
                List.of(
                        new RunScopeChangeEntry(
                                "nodes/review-node/attempt-1/baseline-duplicate.md",
                                "present",
                                18L,
                                "baseline-duplicate-current"
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review-node/attempt-1/notes.md",
                                "present",
                                9L,
                                "notes-current"
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review-node/attempt-1/removed.md",
                                "deleted",
                                0L,
                                null
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review-node/attempt-1/spec.md",
                                "present",
                                19L,
                                "spec-current"
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review-node/attempt-1/takeover-only.md",
                                "present",
                                23L,
                                "takeover-only-current"
                        )
                ),
                result.runScopeChanges()
        );
        Assertions.assertEquals(5, result.filesChanged());
        Assertions.assertEquals(
                ".hgsdlc/nodes/review-node/attempt-1/baseline-duplicate.md",
                result.focusFilePath()
        );
        Assertions.assertEquals("Ready for review", result.statusLabel());
        Assertions.assertTrue(result.gitChanges().isEmpty());
        Assertions.assertTrue(result.repositories().isEmpty());
        Assertions.assertEquals(0, result.addedLines());
        Assertions.assertEquals(0, result.removedLines());
        Assertions.assertEquals(reviewBaseHeadSha, result.reviewBaseHeadSha());
        Assertions.assertNull(result.reviewHeadSha());
        Mockito.verify(runScopeSnapshotService).listRunScopeChanges(run);
    }

    @Test
    void returnedTakeoverFocusPrefersCurrentRunScopeEntryOverDeletedPlaceholder() throws Exception {
        Map<String, Object> deleted = runScopeEntry("nodes/review/attempt-1/a-deleted.md", 9L, "deleted");
        Map<String, Object> current = runScopeEntry("nodes/review/attempt-1/z-current.md", 10L, "current");
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of(
                        "run_scope_changes", List.of(deleted, current),
                        "takeover_run_scope_baseline", List.of(deleted, current)
                ),
                List.of(new RunScopeChangeEntry(
                        "nodes/review/attempt-1/z-current.md",
                        "present",
                        10L,
                        "current"
                )),
                true
        );

        GateChangesResult result = fixture.service.collectGateChanges(fixture.gateId, admin());

        Assertions.assertEquals(
                List.of(
                        new RunScopeChangeEntry(
                                "nodes/review/attempt-1/a-deleted.md",
                                "deleted",
                                0L,
                                null
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review/attempt-1/z-current.md",
                                "present",
                                10L,
                                "current"
                        )
                ),
                result.runScopeChanges()
        );
        Assertions.assertEquals(".hgsdlc/nodes/review/attempt-1/z-current.md", result.focusFilePath());
    }

    @Test
    void returnedTakeoverWithoutFullBaselineMaterializesOnlyGateOpenPaths() throws Exception {
        Map<String, Object> changedAtGateOpen = runScopeEntry("nodes/review/attempt-1/changed.md", 10L, "before");
        Map<String, Object> unchangedAtGateOpen = runScopeEntry("nodes/review/attempt-1/unchanged.md", 8L, "same");
        Map<String, Object> deletedAtGateOpen = runScopeEntry("nodes/review/attempt-1/deleted.md", 9L, "deleted");
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of("run_scope_changes", List.of(changedAtGateOpen, unchangedAtGateOpen, deletedAtGateOpen)),
                List.of(
                        new RunScopeChangeEntry("nodes/review/attempt-1/changed.md", "present", 12L, "after"),
                        new RunScopeChangeEntry("nodes/review/attempt-1/unchanged.md", "present", 8L, "same"),
                        new RunScopeChangeEntry("nodes/older/attempt-1/historical.md", "present", 7L, "historical")
                ),
                true
        );

        GateChangesResult result = fixture.service.collectGateChanges(fixture.gateId, admin());

        Assertions.assertEquals(
                List.of(
                        new RunScopeChangeEntry(
                                "nodes/review/attempt-1/changed.md",
                                "present",
                                12L,
                                "after"
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review/attempt-1/deleted.md",
                                "deleted",
                                0L,
                                null
                        ),
                        new RunScopeChangeEntry(
                                "nodes/review/attempt-1/unchanged.md",
                                "present",
                                8L,
                                "same"
                        )
                ),
                result.runScopeChanges()
        );
        Assertions.assertEquals(3, result.filesChanged());
        Assertions.assertEquals(".hgsdlc/nodes/review/attempt-1/changed.md", result.focusFilePath());
        Assertions.assertEquals("Ready for review", result.statusLabel());
        Assertions.assertTrue(result.gitChanges().isEmpty());
        Assertions.assertTrue(result.repositories().isEmpty());
        Assertions.assertEquals(fixture.reviewBaseHeadSha, result.reviewBaseHeadSha());
        Mockito.verify(fixture.runScopeSnapshotService).listRunScopeChanges(Mockito.any(RunEntity.class));
    }

    @Test
    void returnedTakeoverDeletionOnlyIncludesSummaryAndDeletedFocus() throws Exception {
        Map<String, Object> removed = runScopeEntry("nodes/review/attempt-1/removed.md", 10L, "before");
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of(
                        "run_scope_changes", List.of(removed),
                        "takeover_run_scope_baseline", List.of(removed)
                ),
                List.of(),
                true
        );

        GateChangesResult result = fixture.service.collectGateChanges(fixture.gateId, admin());

        Assertions.assertEquals(
                List.of(new RunScopeChangeEntry(
                        "nodes/review/attempt-1/removed.md",
                        "deleted",
                        0L,
                        null
                )),
                result.runScopeChanges()
        );
        Assertions.assertEquals(1, result.filesChanged());
        Assertions.assertEquals(".hgsdlc/nodes/review/attempt-1/removed.md", result.focusFilePath());
        Assertions.assertEquals("Ready for review", result.statusLabel());
        Assertions.assertTrue(result.gitChanges().isEmpty());
        Assertions.assertTrue(result.repositories().isEmpty());
        Assertions.assertEquals(fixture.reviewBaseHeadSha, result.reviewBaseHeadSha());
        Assertions.assertNull(result.reviewHeadSha());
    }

    @Test
    void buildGateDiffReturnsExplicitDeletedPlaceholderForCumulativeRunScopeDeletion() throws Exception {
        Map<String, Object> removed = runScopeEntry("nodes/review/attempt-1/removed.md", 10L, "before");
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(removed),
                "takeover_run_scope_baseline", List.of(removed),
                "takeover_completion_mode", "return_to_gate",
                "takeover_completed_at", "2026-08-28T12:00:00Z"
        ));

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/review/attempt-1/removed.md",
                null,
                fixture.admin
        );

        Assertions.assertEquals("", result.originalContent());
        Assertions.assertEquals("", result.modifiedContent());
        Assertions.assertTrue(new ObjectMapper().valueToTree(result).path("deleted").asBoolean());
    }

    @Test
    void buildGateDiffKeepsUnknownAbsentRunScopePathAsNotFound() throws Exception {
        Map<String, Object> removed = runScopeEntry("nodes/review/attempt-1/removed.md", 10L, "before");
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(removed),
                "takeover_run_scope_baseline", List.of(removed),
                "takeover_completion_mode", "return_to_gate",
                "takeover_completed_at", "2026-08-28T12:00:00Z"
        ));

        Assertions.assertThrows(NotFoundException.class, () -> fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/review/attempt-1/not-reviewed.md",
                null,
                fixture.admin
        ));
    }

    @Test
    void returnedTakeoverTreatsPersistedLegacyInvalidUtf8ChecksumAsUnchanged() throws Exception {
        String legacyDecodedUtf8Checksum =
                "83d544ccc223c057d2bf80d3f2a32982c32c3c0db8e2674820da5064783fb097";
        String currentVersionedChecksum =
                "sha256-bytes-v1:ae3f4619b0413d70d3004b9131c3752153074e45725be13b9a148978895e359e"
                        + ":sha256-utf8-v0:" + legacyDecodedUtf8Checksum;
        Map<String, Object> persisted = runScopeEntry(
                "nodes/review/attempt-1/invalid.bin",
                1L,
                legacyDecodedUtf8Checksum
        );
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of(
                        "run_scope_changes", List.of(),
                        "takeover_run_scope_baseline", List.of(persisted)
                ),
                List.of(new RunScopeChangeEntry(
                        "nodes/review/attempt-1/invalid.bin",
                        "present",
                        1L,
                        currentVersionedChecksum
                )),
                true
        );

        GateChangesResult result = fixture.service.collectGateChanges(fixture.gateId, admin());

        Assertions.assertTrue(result.runScopeChanges().isEmpty());
    }

    @Test
    void returnedTakeoverRejectsMalformedFullBaseline() throws Exception {
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of("takeover_run_scope_baseline", Map.of("path", "nodes/review/attempt-1/report.md")),
                List.of(),
                true
        );

        ValidationException error = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service.collectGateChanges(fixture.gateId, admin())
        );

        Assertions.assertEquals("Takeover run-scope baseline is invalid", error.getMessage());
    }

    @Test
    void returnedTakeoverRejectsInvalidPersistedRunScopePaths() throws Exception {
        for (String fieldName : List.of("run_scope_changes", "takeover_run_scope_baseline")) {
            for (String invalidPath : List.of(
                    " ",
                    "/absolute.md",
                    "C:\\absolute.md",
                    "../escape.md",
                    "nodes/./report.md",
                    "nodes//report.md",
                    ".hgsdlc/.hgsdlc/nodes/report.md"
            )) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("run_scope_changes", List.of());
                payload.put("takeover_run_scope_baseline", List.of());
                payload.put(fieldName, List.of(runScopeEntry(invalidPath, 1L, "invalid")));
                ReviewRunScopeFixture fixture = reviewRunScopeFixture(payload, List.of(), true);

                Assertions.assertThrows(
                        ValidationException.class,
                        () -> fixture.service.collectGateChanges(fixture.gateId, admin()),
                        fieldName + ": " + invalidPath
                );
            }
        }
    }

    @Test
    void ordinaryGateRetainsPersistedRunScopeWithoutReadingCurrentSnapshot() throws Exception {
        Map<String, Object> persisted = runScopeEntry("nodes/review/attempt-1/report.md", 10L, "persisted");
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of("run_scope_changes", List.of(persisted)),
                List.of(new RunScopeChangeEntry(
                        "nodes/review/attempt-1/report.md",
                        "present",
                        12L,
                        "current"
                )),
                false
        );

        GateChangesResult result = fixture.service.collectGateChanges(fixture.gateId, admin());

        Assertions.assertEquals(
                List.of(new RunScopeChangeEntry(
                        "nodes/review/attempt-1/report.md",
                        "present",
                        10L,
                        "persisted"
                )),
                result.runScopeChanges()
        );
        Mockito.verifyNoInteractions(fixture.runScopeSnapshotService);
    }

    @Test
    void returnedTakeoverWithoutSnapshotDependencyEmitsCanonicalDeletedPlaceholders() throws Exception {
        Map<String, Object> persisted = runScopeEntry(
                ".hgsdlc\\nodes\\review\\attempt-1\\report.md",
                10L,
                "stale"
        );
        ReviewRunScopeFixture fixture = reviewRunScopeFixture(
                Map.of(
                        "run_scope_changes", List.of(persisted),
                        "takeover_run_scope_baseline", List.of(persisted)
                ),
                List.of(),
                true,
                false
        );

        GateChangesResult result = fixture.service.collectGateChanges(fixture.gateId, admin());

        Assertions.assertEquals(
                List.of(new RunScopeChangeEntry(
                        "nodes/review/attempt-1/report.md",
                        "deleted",
                        0L,
                        null
                )),
                result.runScopeChanges()
        );
        Assertions.assertEquals(1, result.filesChanged());
        Assertions.assertEquals(".hgsdlc/nodes/review/attempt-1/report.md", result.focusFilePath());
    }

    @Test
    void buildGateDiffReadsRunScopeArtifactDuringTakeover() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "takeover_branch", "run/local",
                "takeover_base_head_sha", "base-sha",
                "takeover_remote_name", "origin",
                "takeover_mode", "local"
        ), GateStatus.TAKEOVER_IN_PROGRESS, List.of(new RunScopeChangeEntry(
                "nodes/ai/attempt-1/report.md", "new", 22L, "takeover"
        )));
        Path report = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "edited during takeover");

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/report.md",
                null,
                fixture.admin
        );

        Assertions.assertEquals(".hgsdlc/nodes/ai/attempt-1/report.md", result.path());
        Assertions.assertEquals("edited during takeover", result.modifiedContent());
        Assertions.assertFalse(result.binary());
        Assertions.assertFalse(result.tooLarge());
        Mockito.verifyNoInteractions(fixture.processExecutionPort);
    }

    @Test
    void buildGateDiffMarksLargeRunScopeArtifactWithoutReadingContent() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/large.md", 512_001L, "large"
                ))
        ));
        Path report = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/large.md");
        Files.createDirectories(report.getParent());
        byte[] bytes = new byte[512_001];
        Arrays.fill(bytes, (byte) 'a');
        Files.write(report, bytes);

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/large.md",
                null,
                fixture.admin
        );

        Assertions.assertEquals("", result.modifiedContent());
        Assertions.assertFalse(result.binary());
        Assertions.assertTrue(result.tooLarge());
        Mockito.verifyNoInteractions(fixture.processExecutionPort);
    }

    @Test
    void buildGateDiffMarksBinaryRunScopeArtifactWithoutReadingText() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/blob.bin", 4L, "binary"
                ))
        ));
        Path report = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/blob.bin");
        Files.createDirectories(report.getParent());
        Files.write(report, new byte[] {1, 2, 0, 3});

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/blob.bin",
                null,
                fixture.admin
        );

        Assertions.assertEquals("", result.modifiedContent());
        Assertions.assertTrue(result.binary());
        Assertions.assertFalse(result.tooLarge());
        Mockito.verifyNoInteractions(fixture.processExecutionPort);
    }

    @Test
    void buildGateDiffRejectsExistingRunScopeFileNotListedInCurrentGatePayloadBeforeFilesystemLookup() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(Map.of(
                        "path", "nodes/ai/attempt-1/allowed.md",
                        "status", "present",
                        "size_bytes", 7L,
                        "checksum", "allowed"
                ))
        ));
        Path allowed = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/allowed.md");
        Path hidden = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/hidden.md");
        Files.createDirectories(allowed.getParent());
        Files.writeString(allowed, "allowed");
        Files.writeString(hidden, "hidden");

        Assertions.assertThrows(NotFoundException.class, () -> fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/hidden.md",
                null,
                fixture.admin
        ));

        Mockito.verify(fixture.workspacePort, Mockito.never()).exists(Mockito.any());
        Mockito.verify(fixture.workspacePort, Mockito.never()).readString(Mockito.any(), Mockito.any());
        Mockito.verifyNoInteractions(fixture.processExecutionPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "nodes/ai/attempt-1/prompt.md",
            "nodes/ai/attempt-0/report.md"
    })
    void buildGateDiffRejectsNoisyAndOlderAttemptFilesOutsideApplicableReviewEntries(String relativePath)
            throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/report.md", 7L, "allowed"
                ))
        ));
        Path file = fixture.runRoot.resolve(".hgsdlc").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "private runtime data");

        Assertions.assertThrows(NotFoundException.class, () -> fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/" + relativePath,
                null,
                fixture.admin
        ));

        Mockito.verify(fixture.workspacePort, Mockito.never()).exists(Mockito.any());
        Mockito.verify(fixture.workspacePort, Mockito.never()).readString(Mockito.any(), Mockito.any());
    }

    @Test
    void buildGateDiffRejectsTraversalEvenWhenNormalizedTargetIsListed() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/secret.md", 6L, "secret"
                ))
        ));
        Path secret = fixture.runRoot.resolve(".hgsdlc/nodes/ai/secret.md");
        Files.createDirectories(secret.getParent());
        Files.writeString(secret, "secret");

        Assertions.assertThrows(ValidationException.class, () -> fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/../secret.md",
                null,
                fixture.admin
        ));

        Mockito.verify(fixture.workspacePort, Mockito.never()).exists(Mockito.any());
        Mockito.verify(fixture.workspacePort, Mockito.never()).readString(Mockito.any(), Mockito.any());
    }

    @Test
    void buildGateDiffRejectsListedSymlinkInsteadOfReadingItsTarget() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/link.md", 14L, "link"
                ))
        ));
        Path outside = tempDir.resolve("outside-secret.md");
        Files.writeString(outside, "outside secret");
        Path link = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/link.md");
        Files.createDirectories(link.getParent());
        Files.createSymbolicLink(link, outside);

        Assertions.assertThrows(ValidationException.class, () -> fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/link.md",
                null,
                fixture.admin
        ));

        Mockito.verify(fixture.workspacePort, Mockito.never()).readString(Mockito.any(), Mockito.any());
    }

    @Test
    void buildGateDiffDoesNotFollowParentDirectoryReplacedBySymlinkAfterValidation() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/report.md", 6L, "report"
                ))
        ));
        Path report = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Path attemptDir = report.getParent();
        Path movedAttemptDir = attemptDir.resolveSibling("attempt-1-original");
        Path outsideDir = tempDir.resolve("race-outside");
        Path outside = outsideDir.resolve("report.md");
        Files.createDirectories(report.getParent());
        Files.createDirectories(outsideDir);
        Files.writeString(report, "inside");
        Files.writeString(outside, "outside secret");
        Mockito.doAnswer(invocation -> {
            Files.move(attemptDir, movedAttemptDir);
            Files.createSymbolicLink(attemptDir, outsideDir);
            return Files.size(outside);
        }).when(fixture.workspacePort).size(report.toAbsolutePath().normalize());

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/report.md",
                null,
                fixture.admin
        );

        Assertions.assertEquals("inside", result.modifiedContent());
        Mockito.verify(fixture.workspacePort, Mockito.never()).size(Mockito.any());
        Mockito.verify(fixture.workspacePort, Mockito.never()).readString(Mockito.any(), Mockito.any());
    }

    @Test
    void buildGateDiffCanonicalizesBackslashRunScopePathBeforeRouting() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/report.md", 6L, "report"
                ))
        ));
        Path report = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "inside");

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc\\nodes\\ai\\attempt-1\\report.md",
                null,
                fixture.admin
        );

        Assertions.assertEquals("inside", result.modifiedContent());
        Mockito.verifyNoInteractions(fixture.processExecutionPort);
    }

    @ParameterizedTest
    @ValueSource(strings = {"new", "modified"})
    void buildGateDiffReadsAuthorizedNewOrModifiedRunScopeFile(String status) throws Exception {
        String relativePath = "nodes/ai/attempt-1/" + status + ".md";
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(Map.of(
                        "path", relativePath,
                        "status", status,
                        "size_bytes", 7L,
                        "checksum", status
                ))
        ));
        Path file = fixture.runRoot.resolve(".hgsdlc").resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, status);

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/" + relativePath,
                null,
                fixture.admin
        );

        Assertions.assertEquals(status, result.modifiedContent());
        Assertions.assertFalse(result.deleted());
    }

    @Test
    void buildGateDiffFailsClosedWhenSecureDirectoryTraversalIsUnavailable() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "run_scope_changes", List.of(runScopeEntry(
                        "nodes/ai/attempt-1/report.md", 6L, "report"
                ))
        ));
        Path report = fixture.runRoot.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "inside");
        Assumptions.assumeFalse(supportsNativeOpenAt());

        ValidationException error = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service.buildGateDiff(
                        fixture.gateId,
                        ".hgsdlc/nodes/ai/attempt-1/report.md",
                        null,
                        fixture.admin
                )
        );

        Assertions.assertEquals("Secure run-scope file access is unavailable", error.getMessage());
    }

    private User admin() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private boolean supportsNativeOpenAt() {
        String osName = System.getProperty("os.name", "").toLowerCase();
        return osName.contains("mac") || osName.contains("linux");
    }

    private Map<String, Object> runScopeEntry(String path, long sizeBytes, String checksum) {
        return Map.of(
                "path", path,
                "status", "present",
                "size_bytes", sizeBytes,
                "checksum", checksum
        );
    }

    private ReviewRunScopeFixture reviewRunScopeFixture(
            Map<String, Object> runScopePayload,
            List<RunScopeChangeEntry> currentRunScope,
            boolean returnedTakeover
    ) throws Exception {
        return reviewRunScopeFixture(runScopePayload, currentRunScope, returnedTakeover, true);
    }

    private ReviewRunScopeFixture reviewRunScopeFixture(
            Map<String, Object> runScopePayload,
            List<RunScopeChangeEntry> currentRunScope,
            boolean returnedTakeover,
            boolean includeSnapshotService
    ) throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore core = Mockito.mock(RunGitReviewCore.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        RunRepositoryWorkspaceService repositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunScopeSnapshotService snapshotService = Mockito.mock(RunScopeSnapshotService.class);
        GitReviewService service = includeSnapshotService
                ? new GitReviewService(
                        runRepository,
                        gateRepository,
                        objectMapper,
                        Mockito.mock(RunWorkspacePaths.class),
                        runBranchSyncService,
                        artifactRepository,
                        core,
                        Mockito.mock(WorkspacePort.class),
                        repositoryWorkspaceService,
                        snapshotService
                ,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)))
                : new GitReviewService(
                        runRepository,
                        gateRepository,
                        objectMapper,
                        Mockito.mock(RunWorkspacePaths.class),
                        runBranchSyncService,
                        artifactRepository,
                        core,
                        Mockito.mock(WorkspacePort.class),
                        repositoryWorkspaceService
                , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(tempDir.resolve("review-run-" + runId).toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        String reviewBaseHeadSha = "1111111111111111111111111111111111111111";
        Map<String, Object> payload = new LinkedHashMap<>(runScopePayload);
        if (returnedTakeover) {
            payload.put("takeover_completion_mode", "return_to_gate");
            payload.put("takeover_completed_at", "2026-08-28T12:00:00Z");
            payload.put("review_base_head_shas", Map.of("main", reviewBaseHeadSha));
        }
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .payloadJson(objectMapper.writeValueAsString(payload))
                .openedAt(Instant.parse("2026-08-28T11:00:00Z"))
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                tempDir.resolve("review-main-" + runId),
                null,
                "main",
                "run/test",
                null
        );
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(repositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        Mockito.when(runBranchSyncService.isCommitObjectId(run, repository, reviewBaseHeadSha)).thenReturn(true);
        Mockito.when(core.listChanges(
                Mockito.eq(run),
                Mockito.eq(repository),
                Mockito.any(RunGitReviewCore.DiffBase.class)
        )).thenReturn(List.of());
        Mockito.when(snapshotService.listRunScopeChanges(run)).thenReturn(currentRunScope);
        return new ReviewRunScopeFixture(gateId, service, snapshotService, reviewBaseHeadSha);
    }

    private TestFixture fixture() throws Exception {
        return fixture(Map.of());
    }

    private TestFixture fixture(Map<String, Object> gatePayload) throws Exception {
        return fixture(gatePayload, GateStatus.AWAITING_DECISION);
    }

    private TestFixture fixture(Map<String, Object> gatePayload, GateStatus gateStatus) throws Exception {
        return fixture(gatePayload, gateStatus, List.of());
    }

    private TestFixture fixture(
            Map<String, Object> gatePayload,
            GateStatus gateStatus,
            List<RunScopeChangeEntry> currentRunScopeChanges
    ) throws Exception {
        return fixture(gatePayload, gateStatus, currentRunScopeChanges, GateKind.HUMAN_APPROVAL);
    }

    private TestFixture fixture(
            Map<String, Object> gatePayload,
            GateStatus gateStatus,
            List<RunScopeChangeEntry> currentRunScopeChanges,
            GateKind gateKind
    ) throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.spy(new DefaultWorkspaceAdapter());
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        ProducedArtifactPaths producedArtifactPaths = Mockito.mock(ProducedArtifactPaths.class);
        RunScopeSnapshotService runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());
        RunWorkspacePaths paths = new RunWorkspacePaths(settingsService, workspaceFs);
        RunGitReviewCore core = new RunGitReviewCore(
                gitProperties(30),
                paths,
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
        GitReviewService service = new GitReviewService(
                runRepository,
                gateRepository,
                objectMapper,
                paths,
                Mockito.mock(RunBranchSyncService.class),
                artifactRepository,
                core,
                workspacePort,
                null,
                runScopeSnapshotService
        ,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        Path runRoot = tempDir.resolve("run-" + runId);
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(runRoot.toString())
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(gateKind)
                .status(gateStatus)
                .payloadJson(gatePayload.isEmpty() ? null : objectMapper.writeValueAsString(gatePayload))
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
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(currentRunScopeChanges);
        return new TestFixture(gateId, runRoot, service, processExecutionPort, workspacePort, admin);
    }

    private record TestFixture(
            UUID gateId,
            Path runRoot,
            GitReviewService service,
            ProcessExecutionPort processExecutionPort,
            WorkspacePort workspacePort,
            User admin
    ) {
    }

    private record ReviewRunScopeFixture(
            UUID gateId,
            GitReviewService service,
            RunScopeSnapshotService runScopeSnapshotService,
            String reviewBaseHeadSha
    ) {
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
