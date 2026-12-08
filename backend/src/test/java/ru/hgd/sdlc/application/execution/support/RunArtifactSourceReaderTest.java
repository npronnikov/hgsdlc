package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.command.CreateGateReviewCommentCommand.SelectionRange;
import ru.hgd.sdlc.domain.shared.ValidationException;
import static org.junit.jupiter.api.Assertions.*;

class RunArtifactSourceReaderTest {
    @Test
    void secureReadUnavailableDoesNotFallBackToAnUnprotectedRead() throws Exception {
        var workspace = org.mockito.Mockito.mock(ru.hgd.sdlc.application.shared.port.out.WorkspacePort.class);
        var paths = org.mockito.Mockito.mock(RunWorkspacePaths.class);
        var run = ru.hgd.sdlc.domain.execution.RunEntity.builder().id(java.util.UUID.randomUUID()).build();
        java.nio.file.Path root = java.nio.file.Path.of("/trusted-run");
        java.nio.file.Path scope = root.resolve(".hgsdlc");
        org.mockito.Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(root);
        org.mockito.Mockito.when(paths.resolveRunScopeRoot(root)).thenReturn(scope);
        org.mockito.Mockito.when(workspace.exists(scope.resolve("report.md"))).thenReturn(true);
        org.mockito.Mockito.when(workspace.readFileSecurely(root, scope.resolve("report.md"), 512_000L))
                .thenThrow(new ru.hgd.sdlc.application.shared.port.out.WorkspacePort.SecureFileAccessUnavailableException());
        var reader = new RunArtifactSourceReader(workspace, paths);
        assertThrows(ValidationException.class, () -> reader.read(java.util.UUID.randomUUID(), run, "report.md", false, null, null, null));
        assertThrows(ValidationException.class, () -> reader.read(java.util.UUID.randomUUID(), run, "../../secret", false, null, null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\nb\n", "a\r\nb\r\n", "a\rb\r", "\ufeffa\nb\n"})
    void sourceNormalizationPreservesFinalNewline(String raw) {
        assertEquals("a\nb\n", RunArtifactSourceReader.normalize(raw));
        assertEquals("a\nb", RunArtifactSourceReader.normalize("a\r\nb"));
    }

    @Test
    void monacoCoordinatesUseUtf16AndExclusiveEndIncludingNewlines() {
        String text = "😀 text\nsecond\n";
        assertDoesNotThrow(() -> RunArtifactSourceReader.requireSelection(text, new SelectionRange(1,1,1,3), "😀"));
        assertDoesNotThrow(() -> RunArtifactSourceReader.requireSelection(text, new SelectionRange(1,3,2,4), " text\nsec"));
        assertDoesNotThrow(() -> RunArtifactSourceReader.requireSelection(text, new SelectionRange(2,7,3,1), "\n"));
        for (SelectionRange invalid : java.util.List.of(new SelectionRange(0,1,1,2), new SelectionRange(1,0,1,2),
                new SelectionRange(1,1,4,1), new SelectionRange(1,1,1,1), new SelectionRange(2,1,1,1),
                new SelectionRange(1,1,1,9), new SelectionRange(null,1,1,3))) {
            assertThrows(ValidationException.class, () -> RunArtifactSourceReader.requireSelection(text, invalid, "😀"));
        }
        assertThrows(ValidationException.class, () -> RunArtifactSourceReader.requireSelection(text, new SelectionRange(1,1,1,2), "😀"));
        assertThrows(ValidationException.class, () -> RunArtifactSourceReader.requireSelection(text, new SelectionRange(1,1,1,3), ""));
    }
}
