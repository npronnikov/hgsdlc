package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
@RequiredArgsConstructor
@Slf4j
public class AgentMcpDiagnosticsAdapter implements McpDiagnosticsPort {
    private final SettingsService settings;
    private final McpDiagnosticWorkspace materializer;
    private final RunWorkspaceBootstrap bootstrap;
    private final AcpProcessLauncher launcher;
    private final AcpProcessManager processes;
    private final List<AgentMcpProbe> probes;

    @Override
    public McpDiagnosticResult diagnose(String serverName, McpRunSnapshot.Setting setting, Map<String, String> environment,
                                        boolean administrator, boolean approveForThisCheck, Duration timeout) {
        String agent = settings.getRuntimeCodingAgent();
        if (approveForThisCheck && (!administrator || !"gigacode".equals(agent))) {
            return McpDiagnosticResult.failure("CONFIGURATION", "Approval for this check requires GigaCode and administrator access.");
        }
        AgentMcpProbe probe = probes.stream().filter(p -> p.supports(agent)).findFirst().orElse(null);
        if (probe == null) return McpDiagnosticResult.failure("UNSUPPORTED", "MCP diagnostics unavailable for " + agent);
        long deadline = System.nanoTime() + timeout.toNanos();
        UUID slot = null;
        Path workspace = null;
        try {
            slot = processes.acquireTransientSlot();
            Path workspaceRoot = Path.of(settings.getWorkspaceRoot()).toAbsolutePath().normalize();
            workspace = Files.createTempDirectory(Files.createDirectories(workspaceRoot), ".mcp-check-");
            bootstrap.materializeAgentSettingsJson(agent, workspace);
            var rendered = materializer.materialize(agent, workspace, serverName, setting);
            var request = new AgentMcpProbe.Request(agent, serverName, settings.getRuntimeAgentLaunchCommand(agent),
                    workspace, rendered.additionalCliArgs(), environment, deadline, launcher, administrator, approveForThisCheck,
                    settings.isAgentLoginShellEnabled());
            try (var workers = Executors.newVirtualThreadPerTaskExecutor(); request) {
                var job = workers.submit(() -> probe.diagnose(request));
                try {
                    var result = job.get(request.remaining().toNanos(), TimeUnit.NANOSECONDS);
                    return result.withAgentResponse(agent, administrator ? request.output() : null);
                } catch (ExecutionException | TimeoutException ex) {
                    return failure(ex instanceof ExecutionException ? ex.getCause() : ex)
                            .withAgentResponse(agent, !administrator ? null
                                    : ex instanceof TimeoutException ? request.output() : request.failureOutput());
                } finally {
                    if (!job.isDone()) job.cancel(true);
                }
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            return failure(ex).withAgentResponse(agent, null);
        } finally {
            if (workspace != null) {
                try { FileSystemUtils.deleteRecursively(workspace); }
                catch (IOException e) { log.warn("Cannot remove MCP diagnostic directory {}", workspace, e); }
            }
            if (slot != null) processes.releaseTransientSlot(slot);
        }
    }

    private McpDiagnosticResult failure(Throwable cause) {
        if (cause instanceof TimeoutException || cause instanceof HttpTimeoutException) {
            return McpDiagnosticResult.failure("TIMEOUT", "Agent MCP check timed out");
        }
        if (cause instanceof ValidationException) {
            return McpDiagnosticResult.failure("CONFIGURATION", cause.getMessage());
        }
        String message = cause.getMessage();
        return McpDiagnosticResult.failure("AGENT_STATUS",
                message == null || message.isBlank() ? "Agent MCP check failed" : message);
    }
}
