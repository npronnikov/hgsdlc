package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeoutException;

@Component
public class AgentMcpProbe {

    McpDiagnosticResult diagnose(Request request) throws Exception {
        if (AcpMcpServer.unsupportedOption(request.setting()) != null) {
            return McpDiagnosticResult.failure("UNSUPPORTED", "UNSUPPORTED_OPTIONS");
        }
        Path project = request.workspace().resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG);
        if (request.setting().config().path("connection").hasNonNull("cwd")) Files.createDirectories(project);
        var server = McpWorkspaceMaterializer.prepareServer(request.serverName(), request.setting(), project,
                request.workspace(), (binding, field) -> request.resolvedSecrets().get(binding));
        var started = request.start(isolatedRuntime(request));
        try {
            return new AcpMcpSession().inspect(started.connection(), request, server);
        } catch (AcpRuntimeException error) {
            Object code = error.getDetails().get("agent_error_code");
            if (Integer.valueOf(-32000).equals(code) || "AGENT_AUTH_REQUIRED".equals(error.getErrorCode())) {
                return McpDiagnosticResult.failure("AGENT_STATUS", "AGENT_AUTH_REQUIRED");
            }
            if (Integer.valueOf(-32601).equals(code) || "ACP_COMPLETION_UNSUPPORTED".equals(error.getErrorCode())
                    || "MCP_CONFIG_MATERIALIZATION_FAILED".equals(error.getErrorCode())) {
                return McpDiagnosticResult.unsupportedVersion();
            }
            if ("ACP_TIMEOUT".equals(error.getErrorCode())) return McpDiagnosticResult.failure("TIMEOUT", null);
            return McpDiagnosticResult.unconfirmed();
        }
    }

    private Map<String, String> isolatedRuntime(Request request) throws IOException {
        var root = request.workspace();
        return switch (request.agent()) {
            case "codex" -> {
                Files.createDirectories(root.resolve(".codex-home"));
                yield Map.of();
            }
            case "claude" -> {
                var home = Files.createDirectory(root.resolve(".claude-diagnostic"));
                yield Map.of("CLAUDE_CONFIG_DIR", home.toString(), "CLAUDE_SECURESTORAGE_CONFIG_DIR", home.toString(),
                        "XDG_CACHE_HOME", home.resolve("cache").toString(), "CLAUDE_CODE_TMPDIR", home.resolve("tmp").toString());
            }
            // Keep the installed agent's provider profile, but isolate its session history.
            case "qwen", "gigacode" -> {
                var runtime = Files.createDirectory(root.resolve(".agent-runtime")).toString();
                yield Map.of("QWEN_RUNTIME_DIR", runtime, "GIGACODE_RUNTIME_DIR", runtime);
            }
            default -> throw new IllegalArgumentException("Unsupported MCP agent");
        };
    }

    /** One temporary agent workspace and deadline per click. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    @Accessors(fluent = true)
    static final class Request implements AutoCloseable {
        @Getter private final String agent;
        @Getter private final String serverName;
        private final String launchCommand;
        @Getter private Path workspace;
        private McpDiagnosticDirectory directory;
        @Getter private final McpRunSnapshot.Setting setting;
        @Getter private final Map<String, String> resolvedSecrets;
        private final long deadline;
        private final AcpProcessLauncher launcher;
        private AcpProcessLauncher.StartedAcpProcess started;
        private boolean closed;

        void prepare(Path root) throws IOException, TimeoutException {
            var created = McpDiagnosticDirectory.create(root);
            synchronized (this) {
                if (closed) {
                    created.close();
                    throw new TimeoutException();
                }
                directory = created;
                workspace = created.path();
            }
        }

        public Duration remaining() throws TimeoutException {
            long nanos = deadline - System.nanoTime();
            if (nanos <= 0) throw new TimeoutException("Agent MCP check timed out");
            return Duration.ofNanos(nanos);
        }

        synchronized AcpProcessLauncher.StartedAcpProcess start(Map<String, String> overrides)
                throws IOException, TimeoutException {
            if (closed || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                throw new TimeoutException();
            }
            String command = launchCommand;
            // These agents read the provider's user settings. Do not start unrelated MCP servers.
            if ("qwen".equals(agent) || "gigacode".equals(agent)) {
                command += " --allowed-mcp-server-names=" + quote(serverName);
            }
            // GigaCode omits deferred tools from its session context report.
            if ("gigacode".equals(agent)) {
                command += " --exclude-tools=tool_search";
            }
            // Only temporary agent paths are exported. MCP parameters travel in session/new.
            for (var entry : overrides.entrySet()) {
                command = "export " + entry.getKey() + "=" + quote(entry.getValue()) + "\n" + command;
            }
            try {
                started = launcher.startDiagnostic(command, agent, workspace);
            } catch (StartUnconfirmedException pending) {
                started = new AcpProcessLauncher.StartedAcpProcess(null, pending.process(), null);
                throw pending;
            }
            return started;
        }

        private String quote(String value) {
            return "'" + value.replace("'", "'\"'\"'") + "'";
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            try {
                launcher.stop(started);
            } catch (AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                launcher.deferCleanup(started, directory::close);
                directory = null;
                throw pending;
            } finally {
                if (directory != null) directory.close();
            }
        }
    }
}
