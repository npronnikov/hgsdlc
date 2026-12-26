package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class CatalogGitCommandsTest {
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void cloneUsesOnlyExplicitGitCredentials(@TempDir Path workspace) throws Exception {
        var commands = new CatalogGitCommands(mock(CatalogOperations.class));
        var timeout = Duration.ofSeconds(10);
        var init = commands.run(List.of("git", "init", "--bare", "origin"), workspace, timeout, Map.of());
        assertEquals(0, init.exitCode());
        var wrapper = workspace.resolve("clone.sh");
        Files.writeString(wrapper, """
                set -eu
                test -z "${HGSDLC_ENV_CANARY+x}" || exit 41
                test "$GIT_TERMINAL_PROMPT" = 0 || exit 42
                test "$GIT_CONFIG_VALUE_0" = synthetic-only || exit 43
                exec git clone origin checkout
                """);
        var clone = commands.run(List.of("/bin/sh", wrapper.toString()), workspace, timeout,
                Map.of("GIT_CONFIG_COUNT", "1", "GIT_CONFIG_KEY_0", "http.extraHeader",
                        "GIT_CONFIG_VALUE_0", "synthetic-only"));
        assertEquals(0, clone.exitCode());
        assertTrue(Files.isDirectory(workspace.resolve("checkout/.git")));
    }
}
