package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChildProcessEnvironmentTest {
    @Test
    void replacesInheritedEnvironmentBeforeStartingLoginShell() {
        var builder = new ProcessBuilder("bash", "-lc", "qwen --acp");
        builder.environment().put("UNRELATED_PRIVATE_VALUE", "synthetic-only");
        var allowed = Map.of("PATH", "/usr/local/bin:/usr/bin:/bin", "LANG", "C.UTF-8");
        ChildProcessEnvironment.install(builder, allowed);
        assertTrue(allowed.equals(builder.environment()));
        assertEquals(List.of("bash", "-lc", "qwen --acp"), builder.command());
    }

    @Test
    void onlyNamedSettingsAndAbsoluteDirectoriesReachTheChild() {
        var host = new HashMap<String, String>();
        for (String key : List.of("DB_PASSWORD", "HGSDLC_SECRET_STORE_ENCRYPTION_KEY", "JAVA_OPTS",
                "JAVA_TOOL_OPTIONS", "BASH_ENV", "SSH_AUTH_SOCK", "UNKNOWN_PRIVATE_VALUE")) {
            host.put(key, "synthetic-only");
        }
        var bin = Path.of("tools").toAbsolutePath().toString();
        host.put("PATH", String.join(File.pathSeparator, "", ".", bin, "", "relative"));
        host.put("HOME", "relative");
        host.put("LANG", "C");
        var prepared = ChildProcessEnvironment.base(host);
        assertTrue(Map.of("PATH", bin, "LANG", "C").equals(prepared));
        host.put("HGSDLC_IMAGE_RUNTIME", "true");
        assertFalse(ChildProcessEnvironment.base(host).get("PATH").contains(bin));
    }
}
