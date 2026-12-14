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

    @Test
    void runScopeChecksumCarriesRawAndLegacyUtf8DigestsWithoutWholeFileRead() throws Exception {
        Path path = tempDir.resolve("legacy-invalid-utf8.bin");
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        Mockito.when(workspacePort.exists(path)).thenReturn(true);
        Mockito.when(workspacePort.isDirectory(path)).thenReturn(false);
        Mockito.when(workspacePort.readChunk(path, 0L, 65_536))
                .thenReturn(new WorkspacePort.ReadChunkResult(0L, 1L, new byte[] {(byte) 0xc3}, 1));
        WorkspaceFs workspaceFs = new WorkspaceFs(workspacePort);

        String checksum = workspaceFs.runScopeChecksumOrNull(path);

        Assertions.assertEquals(
                "sha256-bytes-v1:ae3f4619b0413d70d3004b9131c3752153074e45725be13b9a148978895e359e"
                        + ":sha256-utf8-v0:83d544ccc223c057d2bf80d3f2a32982c32c3c0db8e2674820da5064783fb097",
                checksum
        );
        Mockito.verify(workspacePort, Mockito.never()).readAllBytes(path);
    }

    @Test
    void runScopeChecksumCompatibilityMatchesLegacyTextAndUnversionedRawTokens() {
        String raw = "ae3f4619b0413d70d3004b9131c3752153074e45725be13b9a148978895e359e";
        String legacy = "83d544ccc223c057d2bf80d3f2a32982c32c3c0db8e2674820da5064783fb097";
        String current = "sha256-bytes-v1:" + raw + ":sha256-utf8-v0:" + legacy;

        Assertions.assertTrue(WorkspaceFs.runScopeChecksumsMatch(legacy, current));
        Assertions.assertTrue(WorkspaceFs.runScopeChecksumsMatch(raw, current));
    }

    @Test
    void runScopeChecksumCompatibilityUsesRawDigestBetweenVersionedSnapshots() {
        String legacy = "83d544ccc223c057d2bf80d3f2a32982c32c3c0db8e2674820da5064783fb097";
        String first = "sha256-bytes-v1:"
                + "ae3f4619b0413d70d3004b9131c3752153074e45725be13b9a148978895e359e"
                + ":sha256-utf8-v0:" + legacy;
        String second = "sha256-bytes-v1:"
                + "d7de7e7d2bb5626a5513ee4ee1b9d74515aca76de1dd84a54c02c7f270065d15"
                + ":sha256-utf8-v0:" + legacy;

        Assertions.assertFalse(WorkspaceFs.runScopeChecksumsMatch(first, second));
    }

    @Test
    void runScopeChecksumCompatibilityRejectsBlankAndMalformedTokens() {
        Assertions.assertFalse(WorkspaceFs.runScopeChecksumsMatch("", ""));
        Assertions.assertFalse(WorkspaceFs.runScopeChecksumsMatch("same", "same"));
        Assertions.assertFalse(WorkspaceFs.runScopeChecksumsMatch(
                "sha256-bytes-v1:bad:sha256-utf8-v0:bad",
                "sha256-bytes-v1:bad:sha256-utf8-v0:bad"
        ));
    }
}
