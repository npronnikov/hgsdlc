package ru.hgd.sdlc.application.execution.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

class ArtifactMaterializerReworkKeepTest {

    @Test
    void runScopedLiteralArtifactMustChangeRelativeToCarryForwardBaseline() {
        TestFixture fixture = new TestFixture();
        when(fixture.workspacePort.exists(fixture.explicitPath)).thenReturn(true);
        when(fixture.workspaceFs.fileChecksumOrNull(fixture.explicitPath)).thenReturn("same-checksum");

        assertThrows(
                ru.hgd.sdlc.application.execution.service.RunStepService.NodeFailureException.class,
                () -> fixture.materializer.validateNodeOutputs(
                        fixture.run,
                        fixture.node,
                        fixture.execution,
                        Map.of(),
                        Map.of(),
                        Map.of(fixture.explicitPath.toString(), "same-checksum"),
                        AttemptArtifactPolicy.reworkKeep(),
                        true,
                        true
                )
        );
    }

    @Test
    void changedRunScopedLiteralArtifactPassesDuringKeepRework() {
        TestFixture fixture = new TestFixture();
        when(fixture.workspacePort.exists(fixture.explicitPath)).thenReturn(true);
        when(fixture.workspaceFs.fileChecksumOrNull(fixture.explicitPath)).thenReturn("after-checksum");

        assertDoesNotThrow(() -> fixture.materializer.validateNodeOutputs(
                fixture.run,
                fixture.node,
                fixture.execution,
                Map.of(),
                Map.of(),
                Map.of(fixture.explicitPath.toString(), "before-checksum"),
                AttemptArtifactPolicy.reworkKeep(),
                true,
                true
        ));
    }

    private static final class TestFixture {
        private final ArtifactPathResolver artifactPathResolver = mock(ArtifactPathResolver.class);
        private final WorkspaceFs workspaceFs = mock(WorkspaceFs.class);
        private final RunWorkspacePaths runWorkspacePaths = mock(RunWorkspacePaths.class);
        private final WorkspacePort workspacePort = mock(WorkspacePort.class);
        private final AuditTxService auditTxService = mock(AuditTxService.class);
        private final ClockPort clockPort = mock(ClockPort.class);
        private final ProducedArtifactValidationStrategySelector selector =
                new ProducedArtifactValidationStrategySelector(List.of(
                        new RunReworkKeepChangedExplicitValidationStrategy(),
                        new ProjectReworkKeepExistsGlobValidationStrategy(),
                        new StrictChangedGlobValidationStrategy(),
                        new DefaultExplicitExistsValidationStrategy()
                ));
        private final ArtifactMaterializer materializer = new ArtifactMaterializer(
                artifactPathResolver,
                workspaceFs,
                runWorkspacePaths,
                workspacePort,
                auditTxService,
                clockPort,
                selector
        );
        private final RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .createdAt(Instant.now())
                .build();
        private final NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("propose")
                .attemptNo(2)
                .build();
        private final NodeModel node = NodeModel.builder()
                .producedArtifacts(List.of(PathRequirement.builder()
                        .scope("run")
                        .path("proposal-summary.md")
                        .required(true)
                        .build()))
                .build();
        private final Path explicitPath = Path.of("/tmp/runtime/.hgsdlc/nodes/propose/attempt-2/proposal-summary.md");

        private TestFixture() {
            when(runWorkspacePaths.isGlobPattern("proposal-summary.md")).thenReturn(false);
            when(artifactPathResolver.resolveProducedArtifactPath(run, execution, "run", "proposal-summary.md"))
                    .thenReturn(explicitPath);
            when(artifactPathResolver.artifactKeyForPath("proposal-summary.md")).thenReturn("proposal-summary");
            when(artifactPathResolver.toArtifactScope("run")).thenReturn(ru.hgd.sdlc.domain.execution.ArtifactScope.RUN);
        }
    }
}
