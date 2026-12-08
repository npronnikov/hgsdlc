package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ArtifactMaterializerProducedFailuresTest {

    @Test
    void collectingModeReportsEveryMissingRequiredArtifact() {
        TestFixture fixture = new TestFixture(false);
        List<Map<String, Object>> failures = new ArrayList<>();

        RunStepService.NodeFailureException error = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> fixture.materializer.validateNodeOutputs(
                        fixture.run, fixture.node, fixture.execution,
                        Map.of(), Map.of(), Map.of(), AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL),
                        true, true, failures));

        Assertions.assertEquals("NODE_VALIDATION_FAILED", error.getErrorCode());
        Assertions.assertEquals("Required produced artifact missing: task-key.md", error.getMessage());
        Assertions.assertEquals(2, failures.size());
        Assertions.assertEquals("task-key.md", failures.get(0).get("path"));
        Assertions.assertEquals("run", failures.get(0).get("scope"));
        Assertions.assertEquals(fixture.firstPath.toString(), failures.get(0).get("expected"));
        Assertions.assertEquals("Required produced artifact missing: task-key.md", failures.get(0).get("message"));
        Assertions.assertEquals("prd.md", failures.get(1).get("path"));
        Assertions.assertEquals(List.copyOf(failures), error.getDetails().get("failures"));
    }

    @Test
    void collectingModeStillRecordsArtifactsThatExist() {
        TestFixture fixture = new TestFixture(true);
        List<Map<String, Object>> failures = new ArrayList<>();

        Assertions.assertThrows(RunStepService.NodeFailureException.class,
                () -> fixture.materializer.validateNodeOutputs(
                        fixture.run, fixture.node, fixture.execution,
                        Map.of(), Map.of(), Map.of(), AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL),
                        true, true, failures));

        Assertions.assertEquals(1, failures.size());
        Assertions.assertEquals("prd.md", failures.get(0).get("path"));
        // run без per-attempt checkpoint-ов записывает версию по (run, node, key) — без execution id
        verify(fixture.auditTxService).recordArtifactVersion(
                eq(fixture.run.getId()), eq("propose"), Mockito.any(),
                eq(fixture.firstPath.toString()), Mockito.isNull(),
                Mockito.any(ru.hgd.sdlc.domain.execution.ArtifactKind.class), Mockito.any(), Mockito.anyLong());
    }

    @Test
    void defaultModeKeepsFailingOnTheFirstMissingArtifact() {
        TestFixture fixture = new TestFixture(false);

        RunStepService.NodeFailureException error = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> fixture.materializer.validateNodeOutputs(
                        fixture.run, fixture.node, fixture.execution,
                        Map.of(), Map.of(), Map.of(), AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL),
                        true, true));

        Assertions.assertEquals("Required produced artifact missing: task-key.md", error.getMessage());
        Assertions.assertTrue(error.getDetails().isEmpty());
        verify(fixture.auditTxService, never()).recordArtifactVersion(
                any(), any(), any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    void collectingModeReportsMissingExpectedMutationAlongsideProducedFailures() {
        TestFixture fixture = new TestFixture(false);
        when(fixture.artifactPathResolver.resolveExpectedMutationCandidatePaths(any(), any()))
                .thenReturn(List.of());
        NodeModel mutationNode = NodeModel.builder()
                .producedArtifacts(fixture.node.getProducedArtifacts())
                .expectedMutations(List.of(
                        PathRequirement.builder().scope("project").path("src/module.ts").required(true).build()))
                .build();
        List<Map<String, Object>> failures = new ArrayList<>();

        RunStepService.NodeFailureException error = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> fixture.materializer.validateNodeOutputs(
                        fixture.run, mutationNode, fixture.execution,
                        Map.of(), Map.of(), Map.of(), AttemptArtifactPolicy.strict(AttemptTriggerType.NORMAL),
                        true, true, failures));

        // обе категории собираются одним проходом: сначала produced, затем expected_mutation
        Assertions.assertEquals("NODE_VALIDATION_FAILED", error.getErrorCode());
        Assertions.assertEquals(3, failures.size());
        Assertions.assertEquals("produced", failures.get(0).get("kind"));
        Assertions.assertEquals("mutation", failures.get(2).get("kind"));
        Assertions.assertEquals("src/module.ts", failures.get(2).get("path"));
        Assertions.assertEquals("project", failures.get(2).get("scope"));
        Assertions.assertEquals("Required expected_mutation not detected: src/module.ts", failures.get(2).get("message"));
        Assertions.assertEquals(List.copyOf(failures), error.getDetails().get("failures"));
    }

    private static final class TestFixture {
        private final ArtifactPathResolver artifactPathResolver = mock(ArtifactPathResolver.class);
        private final WorkspaceFs workspaceFs = mock(WorkspaceFs.class);
        private final RunWorkspacePaths runWorkspacePaths = mock(RunWorkspacePaths.class);
        private final WorkspacePort workspacePort = mock(WorkspacePort.class);
        private final AuditTxService auditTxService = mock(AuditTxService.class);
        private final ArtifactMaterializer materializer = new ArtifactMaterializer(
                artifactPathResolver,
                workspaceFs,
                runWorkspacePaths,
                workspacePort,
                auditTxService,
                mock(ClockPort.class),
                // strict(NORMAL) policy only needs the default literal strategy; the rework
                // strategies differ between repository mirrors and are not exercised here
                new ProducedArtifactValidationStrategySelector(List.of(new DefaultExplicitExistsValidationStrategy()))
        );
        private final RunEntity run = RunEntity.builder().id(UUID.randomUUID()).createdAt(Instant.now()).build();
        private final NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID()).runId(run.getId()).nodeId("propose").attemptNo(1).build();
        private final NodeModel node = NodeModel.builder()
                .producedArtifacts(List.of(
                        PathRequirement.builder().scope("run").path("task-key.md").required(true).build(),
                        PathRequirement.builder().scope("run").path("prd.md").required(true).build()))
                .build();
        private final Path firstPath = Path.of("/tmp/runtime/.hgsdlc/nodes/propose/attempt-1/task-key.md");
        private final Path secondPath = Path.of("/tmp/runtime/.hgsdlc/nodes/propose/attempt-1/prd.md");

        private TestFixture(boolean firstExists) {
            when(runWorkspacePaths.isGlobPattern(Mockito.anyString())).thenReturn(false);
            when(artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", "task-key.md")).thenReturn(firstPath);
            when(artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", "prd.md")).thenReturn(secondPath);
            when(workspacePort.exists(firstPath)).thenReturn(firstExists);
            when(workspacePort.exists(secondPath)).thenReturn(false);
            when(workspaceFs.fileChecksumOrNull(firstPath)).thenReturn("checksum");
            Mockito.when(workspaceFs.fileSize(firstPath)).thenReturn(10L);
        }
    }
}
