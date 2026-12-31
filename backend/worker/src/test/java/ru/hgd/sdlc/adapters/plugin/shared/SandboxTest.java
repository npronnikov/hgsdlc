package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Sandbox;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SandboxTest {
    @Test
    void requiresAnOwnerAndBothJudgeInputs() {
        assertThrows(IllegalArgumentException.class, () -> Sandbox.project(null));
        assertThrows(IllegalArgumentException.class, () ->
                Sandbox.agent(Path.of("/judge"), Path.of("/state"), List.of(Path.of("/one")), false));
        assertTrue(Sandbox.project(Path.of("/run/1")).readOnlyRoots().isEmpty());
    }
}
