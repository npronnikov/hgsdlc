package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMcpDiagnosticsAdapterTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe probe = mock(AgentMcpProbe.class);
    private final AcpProcessManager processes = mock(AcpProcessManager.class);
    private final UUID slot = UUID.randomUUID();
    private final AtomicReference<Path> root = new AtomicReference<>();

    private McpDiagnosticResult diagnose(boolean admin, Duration timeout) throws Exception {
        return diagnose(admin, timeout, "codex-acp", false, Map.of());
    }

    private McpDiagnosticResult diagnose(boolean admin, Duration timeout, String launchCommand, boolean login,
                                         Map<String, String> env) throws Exception {
        var settings = mock(SettingsService.class);
        when(settings.isAgentLoginShellEnabled()).thenReturn(login);
        when(settings.getRuntimeCodingAgent()).thenReturn("codex");
        when(settings.getWorkspaceRoot()).thenReturn(temp.resolve("runtime-workspace").toString());
        when(settings.getRuntimeAgentLaunchCommand("codex")).thenReturn(launchCommand);
        when(processes.acquireTransientSlot()).thenReturn(slot);
        when(probe.supports("codex")).thenReturn(true);
        var materializer = new McpWorkspaceMaterializer(json, List.of(new CodexMcpConfigRenderer()));
        var adapter = new AgentMcpDiagnosticsAdapter(settings,
                new McpDiagnosticWorkspace(json, materializer, List.of()), mock(RunWorkspaceBootstrap.class),
                new AcpProcessLauncher(settings, json), processes, List.of(probe));
        var config = json.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.invalid",
                "auth":{"type":"BEARER","token":{"kind":"PLAIN","value":"demo"}}}}
                """);
        return adapter.diagnose("example", new McpRunSnapshot.Setting(McpTransport.HTTP, config, List.of()),
                env, admin, false, timeout);
    }

    @Test
    void qwenLoginProfileCanSetPathBeforeAgentHomeIsIsolated() throws Exception {
        Path home = Files.createDirectory(temp.resolve("diagnostic-home"));
        Path profile = Files.writeString(temp.resolve("profile"), """
                if shopt -q login_shell && [[ "$HOME" != "$CHECK_HOME" ]]; then
                    export PATH="$FIXTURE_BIN:$PATH"
                fi
                """);
        Path cli = Files.writeString(temp.resolve("qwen-home-probe"), "#!/bin/sh\nprintenv HOME\n");
        assertTrue(cli.toFile().setExecutable(true));
        var env = Map.of("HOME", home.toString(), "CHECK_HOME", home.toString(),
                "FIXTURE_BIN", temp.toString(), "BASH_ENV", profile.toString());
        var builder = McpDiagnosticShell.prepare("qwen-home-probe", "qwen", temp, env, true);
        var process = AcpProcessLauncher.startProcess(builder.redirectErrorStream(true));
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertEquals(0, process.waitFor(), output);
        assertEquals(home.toString(), output);
    }

    @Test
    void claudeCanReadCredentialsFromTheShellProfileConfigDirectory() throws Exception {
        Path config = Files.createDirectory(temp.resolve("operator"));
        Files.writeString(config.resolve(".credentials.json"), "{}");
        Path profile = Files.writeString(temp.resolve("profile"), "export CLAUDE_CONFIG_DIR=\"$PWD/operator\"\n");
        var builder = McpDiagnosticShell.prepare("[[ -f \"$CLAUDE_CONFIG_DIR/.credentials.json\" ]]",
                "claude", temp, Map.of("BASH_ENV", profile.toString()), false);
        assertEquals(0, AcpProcessLauncher.startProcess(builder).waitFor());
    }

    @Test
    void openCodeDiagnosticPasswordSurvivesProfileWithoutEnteringShellArguments() throws Exception {
        Path profile = temp.resolve("profile");
        Files.writeString(profile, """
                export OPENCODE_SERVER_PASSWORD=operator
                set -x
                printf '%s' "$BASH_EXECUTION_STRING" > argv
                """);
        var settings = mock(SettingsService.class);
        var launcher = new AcpProcessLauncher(settings, new ObjectMapper());
        String password = "fixture-only secret 'with quotes'";
        var process = AcpProcessLauncher.startProcess(McpDiagnosticShell.prepare("printenv OPENCODE_SERVER_PASSWORD",
                "opencode", temp, Map.of("BASH_ENV", profile.toString(), "OPENCODE_SERVER_PASSWORD", password), true));
        try {
            assertEquals(password, new String(process.getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8).strip());
            assertEquals(0, process.waitFor());
            String trace = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertFalse(trace.contains("fixture-only"));
            String argv = Files.readString(temp.resolve("argv"));
            assertTrue(argv.contains("printenv"));
            assertFalse(argv.contains("fixture-only"));
        } finally {
            launcher.stopProcessTree(process);
        }
    }

    @Test
    void rendersSelectedAgentConfigAndRestrictsOutputToAdministrator() throws Exception {
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            String config = Files.readString(request.workspace().resolve(".codex-home/config.toml"));
            assertTrue(config.contains("\"Authorization\" = \"Bearer demo\""));
            request.recordOutput(json.createObjectNode().put("status", "connected"));
            return McpDiagnosticResult.success(2);
        });
        var result = diagnose(false, Duration.ofSeconds(5));
        assertEquals(temp.resolve("runtime-workspace"), root.get().getParent());
        assertTrue(Files.isDirectory(root.get().getParent()));
        assertEquals("codex", result.agent());
        assertEquals(2, result.toolCount());
        assertNull(result.output());
        assertFalse(Files.exists(root.get()));
        assertTrue(diagnose(true, Duration.ofSeconds(5)).output().contains("connected"));
        assertFalse(Files.exists(root.get()));
        verify(processes, times(2)).releaseTransientSlot(slot);
    }

    @ParameterizedTest
    @CsvSource({"true, false", "false, false", "true, true"})
    void nativeLaunchUsesRunShellSettingAndConfiguredExecutable(boolean login, boolean fromPath) throws Exception {
        Path profile = temp.resolve("profile");
        Files.writeString(profile, """
                export PATH="$FIXTURE_BIN:$PATH"
                export CODEX_HOME=/operator/codex
                if shopt -q login_shell; then export TEST_LOGIN=yes; else export TEST_LOGIN=no; fi
                """);
        Path bin = Files.createDirectory(temp.resolve("operator's tools"));
        Path cli = bin.resolve("codex-acp");
        Files.writeString(cli, """
                #!/bin/sh
                [ "$CODEX_HOME" = "$HGSDLC_ACP_WORKSPACE_ROOT/.codex-home" ] || exit 3
                [ "$TEST_LOGIN" = "$EXPECTED_LOGIN" ] || exit 1
                [ "$1" = cli ] && [ "$2" = app-server ] || exit 2
                read -r frame
                echo '{"id":1,"result":{}}'
                read -r frame
                read -r frame
                echo '{"id":2,"result":{"data":[{"name":"example","toolsError":null,"tools":{}}]}}'
                """);
        assertTrue(cli.toFile().setExecutable(true));
        when(probe.diagnose(any())).thenAnswer(call -> new CodexMcpDiagnostics(json).diagnose(call.getArgument(0)));
        String configured = fromPath ? "codex-acp" : "\"" + cli + "\"";
        var result = diagnose(true, Duration.ofSeconds(5), configured, login,
                Map.of("BASH_ENV", profile.toString(), "FIXTURE_BIN", bin.toString(), "EXPECTED_LOGIN", login ? "yes" : "no"));
        assertTrue(result.success(), result.toString());
    }

    @Test
    void earlyAgentExitProvidesBoundedStderrAndExitStatusOnlyToAdmin() throws Exception {
        Path bridge = temp.resolve("codex-acp");
        Files.writeString(bridge, """
                #!/bin/sh
                printf 'obsolete-prefix' >&2
                printf '%010000d' 0 >&2
                printf 'missing native library' >&2
                exit 37
                """);
        assertTrue(bridge.toFile().setExecutable(true));
        when(probe.diagnose(any())).thenAnswer(call -> new CodexMcpDiagnostics(json).diagnose(call.getArgument(0)));
        var admin = diagnose(true, Duration.ofSeconds(5), bridge.toString(), false, Map.of());
        assertEquals("AGENT_STATUS", admin.stage());
        assertNotNull(admin.output());
        assertTrue(admin.output().contains("37"));
        assertTrue(admin.output().endsWith("missing native library"));
        assertFalse(admin.output().contains("obsolete-prefix"));
        assertTrue(admin.output().length() < 8300);
        var project = diagnose(false, Duration.ofSeconds(5), bridge.toString(), false, Map.of());
        assertNull(project.output());
        assertFalse(project.error().contains("missing native library"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void acpExitAfterInitializeRetainsStderrAndExitCode(String agent) throws Exception {
        var settings = mock(SettingsService.class);
        var launcher = new AcpProcessLauncher(settings, json);
        var workspace = Files.createDirectory(temp.resolve("workspace"));
        String command = """
                read -r frame
                echo '{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":1}}'
                read -r frame
                printf 'obsolete-prefix%010000d\nconfiguration file unreadable\n' 0 >&2
                exit 23
                """;
        AgentMcpProbe diagnostics = agent.equals("qwen") ? new QwenMcpDiagnostics(json)
                : new GigacodeMcpDiagnostics(json);
        try (var request = new AgentMcpProbe.Request(agent, "example", command, workspace, List.of(),
                Map.of("HOME", temp.toString()), System.nanoTime() + Duration.ofSeconds(5).toNanos(), launcher)) {
            var result = diagnostics.diagnose(request);
            assertEquals("AGENT_STATUS", result.stage());
            assertNotNull(request.output());
            assertTrue(request.output().contains("Agent exit code 23"));
            assertTrue(request.output().contains("configuration file unreadable"));
            assertFalse(request.output().contains("obsolete-prefix"));
        }
    }

    @Test
    void stopsProcessRemovesDirectoryAndReleasesCapacityOnTimeout() throws Exception {
        AtomicReference<Process> started = new AtomicReference<>();
        when(probe.diagnose(any())).thenAnswer(call -> {
            AgentMcpProbe.Request request = call.getArgument(0);
            root.set(request.workspace());
            var process = request.start(List.of("sleep", "60"), Map.of());
            started.set(process);
            request.recordOutput(json.createObjectNode().put("status", "pending"));
            process.waitFor();
            return McpDiagnosticResult.connected();
        });
        var result = diagnose(true, Duration.ofSeconds(2));
        assertEquals("TIMEOUT", result.stage());
        assertTrue(result.output().contains("pending"));
        assertFalse(started.get().isAlive());
        assertFalse(Files.exists(root.get()));
        verify(processes).releaseTransientSlot(slot);
    }
}
