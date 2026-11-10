package ru.hgd.sdlc.application.benchmark;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.settings.SettingsService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BenchmarkEvidenceCleanupServiceTest {
    @TempDir Path workspace;

    @Test
    void deletesReadOnlyEvidenceWithoutTouchingOtherRuns() throws Exception {
        SettingsService settings = mock(SettingsService.class);
        when(settings.getWorkspaceRoot()).thenReturn(workspace.toString());
        BenchmarkEvidenceCleanupService cleanup = new BenchmarkEvidenceCleanupService(settings);
        UUID target = UUID.randomUUID();
        Path targetRoot = workspace.resolve("benchmark-evidence").resolve(target.toString());
        Path otherRoot = workspace.resolve("benchmark-evidence").resolve(UUID.randomUUID().toString());
        Path readOnly = targetRoot.resolve("case-1/base");
        Files.createDirectories(readOnly);
        Files.writeString(readOnly.resolve("result.txt"), "evidence");
        readOnly.toFile().setWritable(false, false);
        Files.createDirectories(otherRoot);

        cleanup.deleteTree(target);

        assertFalse(Files.exists(targetRoot));
        assertTrue(Files.isDirectory(otherRoot));
    }
}
