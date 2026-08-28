package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.nio.file.Files;
import java.nio.file.Path;

class WorkspaceFsTest {

    @TempDir
    Path tempDir;

    @Test
    void fileChecksumHashesInvalidUtf8AsDistinctRawBytes() throws Exception {
        Path first = tempDir.resolve("first.bin");
        Path second = tempDir.resolve("second.bin");
        Files.write(first, new byte[] {(byte) 0xc3});
        Files.write(second, new byte[] {(byte) 0xe2});
        WorkspaceFs workspaceFs = new WorkspaceFs(new DefaultWorkspaceAdapter());

        String firstChecksum = workspaceFs.fileChecksumOrNull(first);
        String secondChecksum = workspaceFs.fileChecksumOrNull(second);

        Assertions.assertNotEquals(firstChecksum, secondChecksum);
    }

    @Test
    void fileChecksumReadsBoundedChunksInsteadOfWholeFile() throws Exception {
        Path path = tempDir.resolve("chunked.bin");
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        Mockito.when(workspacePort.exists(path)).thenReturn(true);
        Mockito.when(workspacePort.isDirectory(path)).thenReturn(false);
        Mockito.when(workspacePort.readChunk(path, 0L, 65_536))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, 3L, new byte[] {1, 2}, 2));
        Mockito.when(workspacePort.readChunk(path, 2L, 65_536))
                .thenReturn(new WorkspacePort.ReadChunkResult(2L, 3L, new byte[] {3}, 1));
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);

        String checksum = workspaceFs.fileChecksumOrNull(path);

        Assertions.assertEquals(
                "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81",
                checksum
        );
        Mockito.verify(workspacePort, Mockito.never()).readAllBytes(path);
    }
}
