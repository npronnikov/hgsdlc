package ru.hgd.sdlc.runtime.infrastructure.fs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

class DefaultWorkspaceAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void supportsWorkspaceFileOperations() throws Exception {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path nested = tempDir.resolve("a/b");
        Path source = nested.resolve("source.txt");
        Path copy = tempDir.resolve("copy.txt");

        adapter.createDirectories(nested);
        adapter.write(source, "hello".getBytes(StandardCharsets.UTF_8));
        adapter.copy(source, copy, StandardCopyOption.REPLACE_EXISTING);

        Assertions.assertTrue(adapter.exists(source));
        Assertions.assertFalse(adapter.isDirectory(source));
        Assertions.assertEquals("hello", adapter.readString(source, StandardCharsets.UTF_8));
        Assertions.assertEquals(5L, adapter.size(source));
        Assertions.assertTrue(adapter.listRegularFilesRecursively(tempDir).contains(source));
        Assertions.assertTrue(adapter.listRegularFilesRecursively(tempDir).contains(copy));
        Assertions.assertFalse(adapter.listDescendantsReverse(tempDir).isEmpty());

        WorkspacePort.ReadChunkResult chunk = adapter.readChunk(source, 1L, 3);
        Assertions.assertEquals(1L, chunk.normalizedOffset());
        Assertions.assertEquals(5L, chunk.fileLength());
        Assertions.assertEquals("ell", new String(chunk.data(), 0, chunk.bytesRead(), StandardCharsets.UTF_8));
    }

    @Test
    void readStringFailsForMissingFile() {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path missing = tempDir.resolve("missing.txt");
        Assertions.assertThrows(IOException.class, () -> adapter.readString(missing, StandardCharsets.UTF_8));
    }

    @Test
    void globMatchesSlashSeparatedPatternsOnHostFileSystem() throws Exception {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path target = tempDir.resolve("openspec").resolve("changes").resolve("feature").resolve("tasks.md");
        adapter.createDirectories(target.getParent());
        adapter.write(target, "# Tasks\n".getBytes(StandardCharsets.UTF_8));

        Assertions.assertEquals(List.of(target), adapter.glob(tempDir, "openspec/changes/*/tasks.md"));
    }

    @Test
    void secureReadUsesDescriptorRelativeTraversalAndHonorsContentLimit() throws Exception {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path target = tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "inside", StandardCharsets.UTF_8);

        WorkspacePort.SecureReadResult full = adapter.readFileSecurely(tempDir, target, 6L);
        WorkspacePort.SecureReadResult limited = adapter.readFileSecurely(tempDir, target, 5L);

        Assertions.assertEquals(6L, full.size());
        Assertions.assertArrayEquals("inside".getBytes(StandardCharsets.UTF_8), full.content());
        Assertions.assertEquals(6L, limited.size());
        Assertions.assertArrayEquals(new byte[0], limited.content());
    }

    @Test
    void secureReadRejectsSymlinkedIntermediateDirectory() throws Exception {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path outside = tempDir.resolve("outside");
        Path outsideTarget = outside.resolve("nodes/ai/attempt-1/report.md");
        Files.createDirectories(outsideTarget.getParent());
        Files.writeString(outsideTarget, "outside", StandardCharsets.UTF_8);
        Files.createSymbolicLink(tempDir.resolve(".hgsdlc"), outside);

        Assertions.assertThrows(
                IOException.class,
                () -> adapter.readFileSecurely(
                        tempDir,
                        tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.md"),
                        512_000L
                )
        );
    }

    @Test
    void secureReadFailsClosedWhenProviderLacksSecureDirectoryStream() throws Exception {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path target = tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "inside", StandardCharsets.UTF_8);
        Assumptions.assumeFalse(supportsSecureDirectoryStream(tempDir) || supportsNativeOpenAt());

        Assertions.assertThrows(
                WorkspacePort.SecureFileAccessUnavailableException.class,
                () -> adapter.readFileSecurely(tempDir, target, 512_000L)
        );
    }

    @Test
    void secureReadRejectsPathOutsideTrustedRootBeforeFilesystemAccess() {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();

        Assertions.assertThrows(
                IOException.class,
                () -> adapter.readFileSecurely(tempDir, tempDir.resolveSibling("outside.txt"), 512_000L)
        );
    }

    @Test
    void nativeOpenAtFallbackReadsRepeatedlyWithoutLeakingDescriptors() throws Exception {
        Assumptions.assumeFalse(supportsSecureDirectoryStream(tempDir));
        Assumptions.assumeTrue(supportsNativeOpenAt());
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path target = tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "inside", StandardCharsets.UTF_8);

        for (int attempt = 0; attempt < 600; attempt++) {
            WorkspacePort.SecureReadResult result = adapter.readFileSecurely(tempDir, target, 512_000L);
            Assertions.assertArrayEquals("inside".getBytes(StandardCharsets.UTF_8), result.content());
        }
    }

    private boolean supportsSecureDirectoryStream(Path directory) throws Exception {
        try (var stream = Files.newDirectoryStream(directory)) {
            return stream instanceof SecureDirectoryStream<?>;
        }
    }

    private boolean supportsNativeOpenAt() {
        String osName = System.getProperty("os.name", "").toLowerCase();
        return osName.contains("mac") || osName.contains("linux");
    }
}
