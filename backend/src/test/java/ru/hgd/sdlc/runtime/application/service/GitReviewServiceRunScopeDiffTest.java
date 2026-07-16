package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class GitReviewServiceRunScopeDiffTest {

    @TempDir
    Path tempDir;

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
                settingsService,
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
        );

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
        );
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
        );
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
                "checksum", "same-checksum"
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
                "same-checksum"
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
    void buildGateDiffReadsRunScopeArtifactDuringTakeover() throws Exception {
        TestFixture fixture = fixture(Map.of(
                "takeover_branch", "run/local",
                "takeover_base_head_sha", "base-sha",
                "takeover_remote_name", "origin",
                "takeover_mode", "local"
        ), GateStatus.TAKEOVER_IN_PROGRESS);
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
        TestFixture fixture = fixture();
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
        TestFixture fixture = fixture();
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
    void buildGateDiffDoesNotRequireRunScopeFileToBeListedInCurrentGatePayload() throws Exception {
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

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId,
                ".hgsdlc/nodes/ai/attempt-1/hidden.md",
                null,
                fixture.admin
        );

        Assertions.assertEquals("hidden", result.modifiedContent());
        Assertions.assertFalse(result.binary());
        Assertions.assertFalse(result.tooLarge());
        Mockito.verifyNoInteractions(fixture.processExecutionPort);
    }

    private TestFixture fixture() throws Exception {
        return fixture(Map.of());
    }

    private TestFixture fixture(Map<String, Object> gatePayload) throws Exception {
        return fixture(gatePayload, GateStatus.AWAITING_DECISION);
    }

    private TestFixture fixture(Map<String, Object> gatePayload, GateStatus gateStatus) throws Exception {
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
                settingsService,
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
        );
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
                .gateKind(GateKind.HUMAN_APPROVAL)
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
}
