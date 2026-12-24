package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsPort;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
@RequiredArgsConstructor
public class AgentMcpDiagnosticsAdapter implements McpDiagnosticsPort {
    private final AgentWorkspaceSettings settings;
    private final WorkspaceRootProvider workspace;
    private final AcpProcessLauncher launcher;
    private final AgentMcpProbe probe;

    public void cleanAbandonedChecks() {
        try {
            McpDiagnosticDirectory.cleanAbandoned(workspaceRoot());
        } catch (IOException failed) {
            throw new java.io.UncheckedIOException(failed);
        }
    }

    private Path workspaceRoot() {
        return Path.of(workspace.getWorkspaceRoot()).toAbsolutePath().normalize();
    }

    @Override
    public McpDiagnosticResult diagnose(String serverName, McpRunSnapshot.Setting setting, Map<String, String> resolvedSecrets,
                                        Duration timeout) {
        String agent = settings.getRuntimeCodingAgent();
        if (!AcpMcpServer.supports(agent)) return McpDiagnosticResult.failure("UNSUPPORTED", null).withAgent(agent);
        try (var request = new AgentMcpProbe.Request(agent, serverName, settings.getRuntimeAgentLaunchCommand(agent),
                setting, resolvedSecrets, System.nanoTime() + timeout.toNanos(), launcher)) {
            var job = new FutureTask<>(() -> {
                request.prepare(workspaceRoot());
                return probe.diagnose(request);
            });
            Thread.startVirtualThread(job);
            try {
                return job.get(request.remaining().toNanos(), TimeUnit.NANOSECONDS).withAgent(agent);
            } finally {
                job.cancel(true);
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            Throwable cause = ex instanceof ExecutionException ? ex.getCause() : ex;
            var failure = cause instanceof TimeoutException ? McpDiagnosticResult.failure("TIMEOUT", null)
                    : McpDiagnosticResult.unconfirmed();
            return failure.withAgent(agent);
        }
    }
}
