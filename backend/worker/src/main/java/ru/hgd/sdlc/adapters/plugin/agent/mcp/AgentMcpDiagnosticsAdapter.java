package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

@Component
@RequiredArgsConstructor
public class AgentMcpDiagnosticsAdapter implements McpDiagnosticsPort {
    private static final Pattern BARE_VARIABLE = Pattern.compile("\\$[a-zA-Z0-9_]");
    private final AgentWorkspaceSettings settings;
    private final WorkspaceRootProvider workspace;
    private final McpWorkspaceMaterializer materializer;
    private final RunWorkspaceBootstrap bootstrap;
    private final AcpProcessLauncher launcher;
    private final List<AgentMcpProbe> probes;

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
    public McpDiagnosticResult diagnose(String serverName, McpRunSnapshot.Setting setting, Map<String, String> environment,
                                        boolean administrator, boolean approveForThisCheck, Duration timeout) {
        String agent = settings.getRuntimeCodingAgent();
        try {
            return check(agent, serverName, setting, environment, administrator, approveForThisCheck, timeout)
                    .withAgent(agent, administrator);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            return failure(ex instanceof ExecutionException ? ex.getCause() : ex).withAgent(agent, administrator);
        }
    }

    private McpDiagnosticResult check(String agent, String serverName, McpRunSnapshot.Setting setting,
                                      Map<String, String> environment, boolean administrator, boolean approveForThisCheck,
                                      Duration timeout) throws Exception {
        boolean qwenCompatible = "qwen".equals(agent) || "gigacode".equals(agent);
        if (approveForThisCheck && (!administrator || !qwenCompatible)) {
            return McpDiagnosticResult.failure("CONFIGURATION", "ADMIN_REQUIRED");
        }
        AgentMcpProbe probe = probes.stream().filter(p -> p.supports(agent)).findFirst().orElse(null);
        if (probe == null) {
            return McpDiagnosticResult.failure("UNSUPPORTED", null);
        }
        // Qwen-compatible agents expand bare $NAME even in URLs and headers.
        if (!administrator && qwenCompatible && BARE_VARIABLE.matcher(setting.config().toString()).find()) {
            return McpDiagnosticResult.failure("CONFIGURATION", "ADMIN_REQUIRED");
        }
        try (var request = new AgentMcpProbe.Request(agent, serverName, settings.getRuntimeAgentLaunchCommand(agent),
                setting, environment, System.nanoTime() + timeout.toNanos(), launcher, approveForThisCheck)) {
            var job = new FutureTask<>(() -> {
                prepare(request);
                return probe.diagnose(request);
            });
            Thread.startVirtualThread(job);
            try {
                return job.get(request.remaining().toNanos(), TimeUnit.NANOSECONDS);
            } finally {
                job.cancel(true);
            }
        }
    }

    private void prepare(AgentMcpProbe.Request request) throws Exception {
        var directory = McpDiagnosticDirectory.create(workspaceRoot());
        try {
            Path workspace = directory.path();
            bootstrap.materializeAgentSettingsJson(request.agent(), workspace);
            request.remaining();
            Path project = Files.createDirectories(workspace.resolve(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG));
            // The Claude ACP bridge accepts session servers directly and ignores --mcp-config.
            if ("claude".equals(request.agent())) {
                request.prepared(directory, List.of());
                return;
            }
            var rendered = materializer.materialize(new AgentMcpConfigRenderer.RenderRequest(
                    request.agent(), project, workspace, Map.of(request.serverName(), request.setting()), List.of(request.serverName())));
            request.prepared(directory, rendered.additionalCliArgs());
        } catch (Exception | Error ex) {
            directory.close();
            throw ex;
        }
    }

    private McpDiagnosticResult failure(Throwable cause) {
        if (cause instanceof TimeoutException) {
            return McpDiagnosticResult.failure("TIMEOUT", null);
        }
        if (cause instanceof ValidationException) {
            return McpDiagnosticResult.invalidConfig(cause.getMessage());
        }
        return McpDiagnosticResult.unconfirmed();
    }
}
