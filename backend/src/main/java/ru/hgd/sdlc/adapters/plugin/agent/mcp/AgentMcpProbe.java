package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public interface AgentMcpProbe {
    boolean supports(String agent);
    McpDiagnosticResult diagnose(Request request) throws Exception;

    /** One temporary agent workspace and deadline per click. */
    final class Request implements AutoCloseable {
        private static final int OUTPUT_LIMIT = 65536;
        private final UUID contextId = UUID.randomUUID();
        private final String agent;
        private final String serverName;
        private final String launchCommand;
        private final Path workspace;
        private final List<String> cliArgs;
        private final Map<String, String> environment;
        private final boolean loginShell;
        private final boolean administrator;
        private final boolean approveForThisCheck;
        private final long deadline;
        private final AcpProcessLauncher launcher;
        private final List<NativeMcpProcess> processes = new ArrayList<>();
        private boolean closed;
        private volatile String output;

        Request(String agent, String serverName, String launchCommand, Path workspace,
                List<String> cliArgs, Map<String, String> environment, long deadline, AcpProcessLauncher launcher) {
            this(agent, serverName, launchCommand, workspace, cliArgs, environment, deadline, launcher, false, false, false);
        }

        Request(String agent, String serverName, String launchCommand, Path workspace,
                List<String> cliArgs, Map<String, String> environment, long deadline, AcpProcessLauncher launcher,
                boolean administrator, boolean approveForThisCheck, boolean loginShell) {
            this.loginShell = loginShell;
            this.administrator = administrator;
            this.approveForThisCheck = approveForThisCheck;
            this.agent = agent;
            this.serverName = serverName;
            this.launchCommand = launchCommand;
            this.workspace = workspace;
            this.cliArgs = cliArgs;
            this.environment = environment;
            this.deadline = deadline;
            this.launcher = launcher;
        }

        UUID contextId() { return contextId; }
        boolean loginShell() { return loginShell; }
        public boolean administrator() { return administrator; }
        public boolean approveForThisCheck() { return approveForThisCheck; }
        public String agent() { return agent; }
        public String serverName() { return serverName; }
        public String launchCommand() { return launchCommand; }
        public Path workspace() { return workspace; }
        public List<String> cliArgs() { return cliArgs; }
        public Map<String, String> environment() { return environment; }

        public Duration remaining() throws TimeoutException {
            long nanos = deadline - System.nanoTime();
            if (nanos <= 0) throw new TimeoutException("Agent MCP check timed out");
            return Duration.ofNanos(nanos);
        }

        AcpProcessLauncher.StartedAcpProcess startAcp(Map<String, String> env) throws TimeoutException {
            String command = AcpProcessLauncher.appendCliArgs(launchCommand, cliArgs);
            return launcher.start(agent, workspace, command, remaining(),
                    () -> McpDiagnosticShell.prepare(command, agent, workspace, env, loginShell, contextId), this::recordProcessFailure);
        }

        void stopAcp(AcpProcessLauncher.StartedAcpProcess process) {
            launcher.stop(process);
        }

        void runProfileLookup(ProcessBuilder builder) throws IOException, InterruptedException, TimeoutException {
            Process process = AcpProcessLauncher.startProcess(builder);
            try {
                process.getOutputStream().close();
                if (!process.waitFor(remaining().toNanos(), TimeUnit.NANOSECONDS)) {
                    throw new TimeoutException("Agent profile lookup timed out");
                }
                if (process.exitValue() != 0) throw new IOException("Agent profile lookup failed");
            } finally {
                if (process.isAlive()) launcher.stopProcessTree(process);
            }
        }

        public synchronized Process start(List<String> command, Map<String, String> overrides) throws IOException {
            if (closed) throw new IOException("Agent MCP check has ended");
            var env = new HashMap<>(environment);
            env.putAll(overrides);
            String argv = AcpProcessLauncher.appendCliArgs("exec", command);
            Process process = AcpProcessLauncher.startProcess(McpDiagnosticShell.prepare(argv, agent, workspace, env, loginShell, contextId));
            processes.add(new NativeMcpProcess(process));
            return process;
        }

        public void recordOutput(JsonNode response) {
            if (response == null) return;
            String text = response.isTextual() ? response.textValue() : response.toPrettyString();
            output = truncate(text, OUTPUT_LIMIT);
        }

        private static String truncate(String text, int limit) {
            return text.length() <= limit ? text : text.substring(0, limit - 2) + "\n…";
        }

        void recordProcessFailure(Process process, String stderr) {
            output = withExitDetail(NativeMcpProcess.exitDetail(process, stderr, deadline));
        }

        String output() { return output; }

        synchronized String failureOutput() {
            if (processes.isEmpty()) return output;
            return withExitDetail(processes.getLast().exitDetail(deadline));
        }

        private String withExitDetail(String detail) {
            if (detail.isEmpty()) return output;
            return output == null ? detail : truncate(output, OUTPUT_LIMIT - detail.length() - 1) + "\n" + detail;
        }

        @Override
        public synchronized void close() {
            closed = true;
            processes.forEach(nativeProcess -> launcher.stopProcessTree(nativeProcess.process()));
            processes.clear();
        }
    }
}
