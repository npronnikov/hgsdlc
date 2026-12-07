package ru.hgd.sdlc.application.execution.support;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.RunStepService.NodeFailureException;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

class ArtifactMaterializerReworkKeepTest {
    @TempDir Path root;

    @ParameterizedTest
    @ValueSource(strings = {"questions.json", "report.md", "result.txt"})
    void commandMaterializationPreservesUnchangedOutput(String name) throws Exception {
        TestFixture fixture = new TestFixture("run", name, true);
        String original = "{\"kind\":\"human-form\",\"fields\":[]}\n";
        Files.writeString(fixture.path, original);
        var before = fixture.materializer.snapshotExplicitProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());

        fixture.materializer.materializeDeclaredArtifacts(fixture.run, fixture.node, fixture.execution,
                "command", new CommandResult(0, "", "", "", ""), before, AttemptArtifactPolicy.reworkKeep());

        assertEquals(original, Files.readString(fixture.path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"project", "run"})
    void unchangedLiteralOutputPassesKeepRework(String scope) throws Exception {
        TestFixture fixture = new TestFixture(scope, "questions.json", true);
        Files.writeString(fixture.path, "{}\n");
        var before = fixture.materializer.snapshotExplicitProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());
        assertDoesNotThrow(() -> fixture.validate(before, Map.of(), AttemptArtifactPolicy.reworkKeep()));
    }

    @Test
    void changedRunScopedLiteralArtifactPassesDuringKeepRework() throws Exception {
        TestFixture fixture = new TestFixture("run", "questions.json", true);
        Files.writeString(fixture.path, "{}\n");
        var before = fixture.materializer.snapshotExplicitProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());
        Files.writeString(fixture.path, "{\"updated\":true}\n");
        assertDoesNotThrow(() -> fixture.validate(before, Map.of(), AttemptArtifactPolicy.reworkKeep()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"project", "run"})
    void unchangedGlobOutputsPassKeepRework(String scope) throws Exception {
        TestFixture fixture = new TestFixture(scope, "*.json", true);
        Files.writeString(root.resolve("questions.json"), "{}\n");
        var before = fixture.materializer.snapshotGlobProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());
        assertDoesNotThrow(() -> fixture.validate(Map.of(), before, AttemptArtifactPolicy.reworkKeep()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"questions.json", "*.json"})
    void missingRequiredOutputStillFailsKeepRework(String pattern) {
        TestFixture fixture = new TestFixture("run", pattern, true);
        assertThrows(NodeFailureException.class,
                () -> fixture.validate(Map.of(), Map.of(), AttemptArtifactPolicy.reworkKeep()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"questions.json", "*.json"})
    void missingOptionalOutputPassesKeepRework(String pattern) {
        TestFixture fixture = new TestFixture("run", pattern, false);
        assertDoesNotThrow(() -> fixture.validate(Map.of(), Map.of(), AttemptArtifactPolicy.reworkKeep()));
    }

    @Test
    void deletedOutputIsNotReplacedByASyntheticReport() throws Exception {
        TestFixture fixture = new TestFixture("run", "questions.json", true);
        Files.writeString(fixture.path, "{}\n");
        var before = fixture.materializer.snapshotExplicitProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());
        Files.delete(fixture.path);
        fixture.materializer.materializeDeclaredArtifacts(fixture.run, fixture.node, fixture.execution,
                "command", new CommandResult(0, "", "", "", ""), before, AttemptArtifactPolicy.reworkKeep());
        assertThrows(NodeFailureException.class,
                () -> fixture.validate(before, Map.of(), AttemptArtifactPolicy.reworkKeep()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NORMAL", "RETRY", "REWORK_DISCARD"})
    void ordinaryAttemptsRefreshUnchangedFallbackReport(String trigger) throws Exception {
        TestFixture fixture = new TestFixture("project", "report.md", true);
        Files.writeString(fixture.path, "report from previous attempt");
        var before = fixture.materializer.snapshotExplicitProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());

        fixture.materializer.materializeDeclaredArtifacts(fixture.run, fixture.node, fixture.execution,
                "command", new CommandResult(0, "current stdout", "", "", ""), before,
                AttemptArtifactPolicy.strict(AttemptTriggerType.valueOf(trigger)));

        assertNotEquals("report from previous attempt", Files.readString(fixture.path));
        assertTrue(Files.readString(fixture.path).contains("current stdout"));
        assertDoesNotThrow(() -> fixture.validate(before, Map.of(),
                AttemptArtifactPolicy.strict(AttemptTriggerType.valueOf(trigger))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NORMAL", "RETRY", "REWORK_DISCARD"})
    void ordinaryAttemptsRestoreDeletedOutputWithFallback(String trigger) throws Exception {
        TestFixture fixture = new TestFixture("project", "report.md", true);
        Files.writeString(fixture.path, "previous output");
        var before = fixture.materializer.snapshotExplicitProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());
        Files.delete(fixture.path);

        fixture.materializer.materializeDeclaredArtifacts(fixture.run, fixture.node, fixture.execution,
                "command", new CommandResult(0, "", "", "", ""), before,
                AttemptArtifactPolicy.strict(AttemptTriggerType.valueOf(trigger)));

        assertDoesNotThrow(() -> fixture.validate(before, Map.of(),
                AttemptArtifactPolicy.strict(AttemptTriggerType.valueOf(trigger))));
        assertTrue(Files.exists(fixture.path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NORMAL", "RETRY", "REWORK_DISCARD"})
    void unchangedGlobStillFailsStrictAttempts(String trigger) throws Exception {
        TestFixture fixture = new TestFixture("run", "*.json", true);
        Files.writeString(root.resolve("questions.json"), "{}\n");
        var before = fixture.materializer.snapshotGlobProducedArtifacts(fixture.run, fixture.execution,
                fixture.node.getProducedArtifacts());
        assertThrows(NodeFailureException.class, () -> fixture.validate(Map.of(), before,
                AttemptArtifactPolicy.strict(AttemptTriggerType.valueOf(trigger))));
    }

    private final class TestFixture {
        private final ArtifactPathResolver paths = mock(ArtifactPathResolver.class);
        private final WorkspacePort workspace = new DefaultWorkspaceAdapter();
        private final WorkspaceFs fs = new WorkspaceFs(workspace);
        private final RunWorkspacePaths runPaths = mock(RunWorkspacePaths.class);
        private final ClockPort clock = mock(ClockPort.class);
        private final ArtifactMaterializer materializer = new ArtifactMaterializer(paths, fs, runPaths, workspace,
                mock(AuditTxService.class), clock, new ProducedArtifactValidationStrategySelector(List.of(
                        new KeepReworkExistsGlobValidationStrategy(),
                        new StrictChangedGlobValidationStrategy(), new DefaultExplicitExistsValidationStrategy())));
        private final RunEntity run = RunEntity.builder().id(UUID.randomUUID()).createdAt(Instant.now()).build();
        private final NodeExecutionEntity execution = NodeExecutionEntity.builder().id(UUID.randomUUID())
                .runId(run.getId()).nodeId("produce").attemptNo(2).build();
        private final NodeModel node;
        private final Path path;

        private TestFixture(String scope, String pattern, boolean required) {
            path = root.resolve(pattern);
            node = NodeModel.builder().producedArtifacts(List.of(PathRequirement.builder()
                    .scope(scope).path(pattern).required(required).build())).build();
            when(runPaths.isGlobPattern(pattern)).thenReturn(pattern.contains("*"));
            when(paths.defaultScope(scope)).thenReturn(scope);
            when(paths.resolveProducedArtifactPath(run, execution, scope, pattern)).thenReturn(path);
            when(paths.toArtifactScope(scope)).thenReturn("project".equals(scope)
                    ? ru.hgd.sdlc.domain.execution.ArtifactScope.PROJECT : ru.hgd.sdlc.domain.execution.ArtifactScope.RUN);
            when(paths.artifactKeyForPath(pattern)).thenReturn(pattern);
            when(runPaths.resolveGlobBase(run, execution, scope)).thenReturn(root);
            when(paths.resolveProjectProducedArtifactGlob(run, pattern)).thenReturn(
                    new ProjectWorkspacePathResolution(pattern, pattern, "main", root, pattern, path, false, true));
            when(clock.now()).thenReturn(Instant.EPOCH);
        }

        private void validate(Map<String, String> beforeExplicit, Map<String, Map<String, String>> beforeGlob,
                AttemptArtifactPolicy policy) {
            materializer.validateNodeOutputs(run, node, execution, Map.of(), beforeGlob, beforeExplicit,
                    policy, true, true);
        }
    }
}
