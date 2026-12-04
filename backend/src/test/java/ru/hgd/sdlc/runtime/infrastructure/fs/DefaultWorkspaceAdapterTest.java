package ru.hgd.sdlc.runtime.infrastructure.fs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
    void regularDirectoryNoFollowRejectsSymlinkAndMissingPath() throws Exception {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path realDir = tempDir.resolve("real");
        Files.createDirectories(realDir);
        Path symlinkToDir = tempDir.resolve("link");
        Files.createSymbolicLink(symlinkToDir, realDir);
        Path missing = tempDir.resolve("missing");

        Assertions.assertTrue(adapter.isRegularDirectoryNoFollow(realDir));
        Assertions.assertFalse(adapter.isRegularDirectoryNoFollow(symlinkToDir));
        Assertions.assertFalse(adapter.isRegularDirectoryNoFollow(missing));
        Assertions.assertFalse(adapter.isRegularDirectoryNoFollow(null));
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
    void secureReadRejectsPathOutsideTrustedRootBeforeFilesystemAccess() {
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();

        Assertions.assertThrows(
                IOException.class,
                () -> adapter.readFileSecurely(tempDir, tempDir.resolveSibling("outside.txt"), 512_000L)
        );
    }

    @Test
    void secureReadRejectsFifoWithoutBlocking() throws Exception {
        Assumptions.assumeTrue(supportsNativeOpenAt());
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path fifo = tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.pipe");
        Files.createDirectories(fifo.getParent());
        createFifo(fifo);
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        Thread reader = Thread.ofPlatform().daemon().start(() -> {
            try {
                adapter.readFileSecurely(tempDir, fifo, 512_000L);
            } catch (Throwable ex) {
                outcome.set(ex);
            } finally {
                completed.countDown();
            }
        });

        boolean completedWithoutWriter = completed.await(1, TimeUnit.SECONDS);
        if (!completedWithoutWriter) {
            try (var writer = Files.newOutputStream(fifo)) {
                writer.write(1);
            }
            Assertions.assertTrue(completed.await(2, TimeUnit.SECONDS), "FIFO reader could not be released");
        }
        reader.join(2_000L);

        Assertions.assertTrue(completedWithoutWriter, "secure read blocked opening a FIFO");
        Assertions.assertInstanceOf(IOException.class, outcome.get());
    }

    @Test
    void secureReadRejectsDirectoryAsNonRegularFinalTarget() throws Exception {
        Assumptions.assumeTrue(supportsNativeOpenAt());
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path directory = tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Files.createDirectories(directory);

        Assertions.assertThrows(
                IOException.class,
                () -> adapter.readFileSecurely(tempDir, directory, 512_000L)
        );
    }

    @Test
    void nativeOpenAtReadsAndRejectsFifosRepeatedlyWithoutLeakingDescriptors() throws Exception {
        Assumptions.assumeTrue(supportsNativeOpenAt());
        DefaultWorkspaceAdapter adapter = new DefaultWorkspaceAdapter();
        Path target = tempDir.resolve(".hgsdlc/nodes/ai/attempt-1/report.md");
        Path fifo = target.resolveSibling("report.pipe");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "inside", StandardCharsets.UTF_8);
        createFifo(fifo);

        for (int attempt = 0; attempt < 600; attempt++) {
            WorkspacePort.SecureReadResult result = adapter.readFileSecurely(tempDir, target, 512_000L);
            Assertions.assertArrayEquals("inside".getBytes(StandardCharsets.UTF_8), result.content());
            Assertions.assertThrows(
                    IOException.class,
                    () -> adapter.readFileSecurely(tempDir, fifo, 512_000L)
            );
        }
    }

    private void createFifo(Path fifo) throws Exception {
        Process process = new ProcessBuilder("mkfifo", fifo.toString())
                .redirectErrorStream(true)
                .start();
        byte[] output = process.getInputStream().readAllBytes();
        Assertions.assertEquals(
                0,
                process.waitFor(),
                () -> "mkfifo failed: " + new String(output, StandardCharsets.UTF_8)
        );
    }

    private boolean supportsNativeOpenAt() {
        String osName = System.getProperty("os.name", "").toLowerCase();
        return osName.contains("mac") || osName.contains("linux");
    }
}
