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
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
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
                .status(GateStatus.AWAITING_DECISION)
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
