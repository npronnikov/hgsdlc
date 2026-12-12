package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort.DiskSpace;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultDiskSpaceAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void resolvesExistingRootDirectly() {
        DiskSpace space = new DefaultDiskSpaceAdapter().of(tempDir);

        assertTrue(space.totalBytes() > 0);
        assertTrue(space.usableBytes() > 0);
        assertTrue(space.usableBytes() <= space.totalBytes());
    }

    @Test
    void walksToNearestExistingAncestorForFreshInstallRoot() {
        Path notYetCreated = tempDir.resolve("workspace").resolve("not").resolve("yet");

        DiskSpace space = new DefaultDiskSpaceAdapter().of(notYetCreated);

        assertTrue(space.totalBytes() > 0);
    }
}
