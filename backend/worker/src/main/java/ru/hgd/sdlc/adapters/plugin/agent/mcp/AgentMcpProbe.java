package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public interface AgentMcpProbe {
    boolean supports(String agent);
    McpDiagnosticResult diagnose(Request request) throws Exception;

    static JsonNode findServer(JsonNode servers, String name) {
        if (servers.isArray()) {
            for (var server : servers) {
                if (name.equals(server.path("name").textValue())) return server;
            }
        }
        return null;
    }

    /** One temporary agent workspace and deadline per click. */
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    @Accessors(fluent = true)
    final class Request implements AutoCloseable {
        @Getter private final String agent;
        @Getter private final String serverName;
        private final String launchCommand;
        @Getter private Path workspace;
        private List<String> cliArgs;
        private McpDiagnosticDirectory directory;
        @Getter private final McpRunSnapshot.Setting setting;
        @Getter private final Map<String, String> environment;
        private final long deadline;
        private final AcpProcessLauncher launcher;
        @Getter private final boolean approveForThisCheck;
        private Process agentProcess;
        private boolean closed;

        Request(String agent, String serverName, String launchCommand, Path workspace,
                List<String> cliArgs, Map<String, String> environment, long deadline, AcpProcessLauncher launcher) {
            this(agent, serverName, launchCommand, null, environment, deadline, launcher, false);
            this.workspace = workspace;
            this.cliArgs = cliArgs;
        }

        // The worker owns files while preparing them. Once published, the timeout can clean them up.
        synchronized void prepared(McpDiagnosticDirectory directory, List<String> cliArgs) throws TimeoutException {
            remaining();
            if (closed) throw new TimeoutException();
            this.directory = directory;
            this.workspace = directory.path();
            this.cliArgs = cliArgs;
        }

        public Duration remaining() throws TimeoutException {
            long nanos = deadline - System.nanoTime();
            if (nanos <= 0) throw new TimeoutException("Agent MCP check timed out");
            return Duration.ofNanos(nanos);
        }

        Process start(List<String> mode, Map<String, String> overrides) throws IOException, TimeoutException {
            String command = AcpProcessLauncher.appendCliArgs(launchCommand, mode);
            command = AcpProcessLauncher.appendCliArgs(command, cliArgs);
            // Only temporary agent state is isolated after the login profile. MCP values follow Run precedence.
            if (!overrides.isEmpty()) {
                var paths = overrides.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList();
                command = AcpProcessLauncher.appendCliArgs("export", paths) + "\n" + command;
            }
            // Keep each diagnostic CLI in its own Bash job. Once its leader exits, Java can no longer
            // find orphaned descendants via ProcessHandle, but they can still hold our pipes open.
            String script = """
                    set -m
                    (
                    %s
                    ) <&0 &
                    agent_pid=$!
                    agent_status=0
                    wait "$agent_pid" 2>/dev/null || agent_status=$?
                    kill -KILL -- "-$agent_pid" 2>/dev/null || :
                    exit "$agent_status"
                    """.formatted(command);
            return start(command, script);
        }

        private synchronized Process start(String command, String localScript) throws IOException, TimeoutException {
            if (closed || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                throw new TimeoutException();
            }
            try {
                // Claude receives credentials directly in session/new.
                agentProcess = launcher.startDiagnostic(command, localScript, agent, workspace,
                        "claude".equals(agent) ? Map.of() : environment);
            } catch (StartUnconfirmedException pending) {
                agentProcess = pending.process();
                throw pending;
            }
            return agentProcess;
        }

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            if (launcher.hasManagedGroup(agentProcess)) {
                var started = new AcpProcessLauncher.StartedAcpProcess(null, agentProcess, null);
                try {
                    launcher.stop(started);
                } catch (AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                    launcher.deferCleanup(started, () -> {
                        if (directory != null) directory.close();
                    });
                    throw pending;
                }
            }
            try (var cleanup = directory) {
                stopProcess();
            }
        }

        private void stopProcess() {
            if (agentProcess == null || launcher.hasManagedGroup(agentProcess) || !agentProcess.isAlive()) return;
            launcher.stopProcessTree(agentProcess);
            // ProcessHandle can report exit before the JVM reaper updates Process and closes its pipes.
            try {
                agentProcess.waitFor(250, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
