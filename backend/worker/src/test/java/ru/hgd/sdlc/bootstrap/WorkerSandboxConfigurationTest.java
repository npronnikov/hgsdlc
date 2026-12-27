package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static ru.hgd.sdlc.bootstrap.ApplicationRole.*;
import static ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.requireLandlock;

class WorkerSandboxConfigurationTest {
    @Test
    void acceptsOnlyExplicitSupportedModes() {
        assertFalse(requireLandlock("off", STANDALONE, false, ""));
        assertFalse(requireLandlock("off", WORKER, true, "/delegated"));
        assertTrue(requireLandlock("landlock", WORKER, true, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("unknown", WORKER, true, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("landlock", STANDALONE, true, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("landlock", WORKER, false, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("landlock", WORKER, true, "/delegated"));
    }
}
