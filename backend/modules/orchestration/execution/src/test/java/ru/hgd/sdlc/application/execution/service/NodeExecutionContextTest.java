package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NodeExecutionContextTest {
    private final RunEntity run = RunEntity.builder().build();
    private final WorkspacePort workspace = mock(WorkspacePort.class);
    private final ArtifactPathResolver artifacts = mock(ArtifactPathResolver.class);
    private final RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
    private final NodeExecutionSupportService service = new NodeExecutionSupportService(
            null, workspace, artifacts, null, null, null, null, paths, null, 1024);

    private NodeModel step(String kind, String scope, boolean required) {
        var ref = ExecutionContextEntry.builder().type("file_ref").scope(scope)
                .required(required).path("schema.json").build();
        return NodeModel.builder().nodeKind(kind).executionContext(List.of(ref)).build();
    }

    @ParameterizedTest
    @CsvSource({"ai,project", "ai,run", "command,project", "command,run"})
    void fileReferencesCheckPresenceAndTypeBeforePassingAPath(String kind, String scope) {
        Path file;
        if ("project".equals(scope)) {
            var root = Path.of("/work/main");
            when(paths.resolveProjectRoot(run)).thenReturn(root);
            var resolved = new ProjectWorkspacePathResolver(paths).resolveProjectPath(run, "schema.json");
            when(artifacts.resolveProjectArtifactPath(run, "schema.json")).thenReturn(resolved);
            file = root.resolve("schema.json");
        } else {
            file = Path.of("/work/.hgsdlc/schema.json");
            when(paths.resolvePath(run, scope, "schema.json")).thenReturn(file);
        }
        var required = step(kind, scope, true);
        var optional = step(kind, scope, false);
        var missing = assertThrows(NodeFailureException.class, () -> service.resolveExecutionContext(run, required));
        assertEquals("MISSING_EXECUTION_CONTEXT", missing.getErrorCode());
        assertTrue(missing.getMessage().contains("schema.json"));
        assertTrue(service.resolveExecutionContext(run, optional).isEmpty());

        when(workspace.exists(file)).thenReturn(true);
        when(workspace.isDirectory(file)).thenReturn(true);
        var directory = assertThrows(NodeFailureException.class, () -> service.resolveExecutionContext(run, required));
        assertEquals("MISSING_EXECUTION_CONTEXT", directory.getErrorCode());
        assertTrue(service.resolveExecutionContext(run, optional).isEmpty());

        when(workspace.isDirectory(file)).thenReturn(false);
        var expected = List.of(Map.of("type", "file_ref", "path", file.toString(), "transfer_mode", "by_ref"));
        assertEquals(expected, service.resolveExecutionContext(run, required));
        assertEquals(expected, service.resolveExecutionContext(run, optional));
    }
}
