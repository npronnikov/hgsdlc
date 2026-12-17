package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.exception.AuthException;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServer;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServerCommand;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

@Component
@Primary
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerMcpDiagnosticsClient implements DiagnoseMcpServer {
    private static final McpDiagnosticResult UNAVAILABLE = McpDiagnosticResult.failure("REQUEST_FAILED", null);

    private final AuthorizationService authorization;
    private final WorkerRegistryRepository registry;
    private final RuntimeModelSelection selections;
    private final SettingsRepository settings;
    private final HttpServletRequest caller;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    WorkerMcpDiagnosticsClient(AuthorizationService authorization, WorkerRegistryRepository registry,
            RuntimeModelSelection selections, SettingsRepository settings, HttpServletRequest caller, ObjectMapper mapper) {
        this.authorization = authorization;
        this.registry = registry;
        this.selections = selections;
        this.settings = settings;
        this.caller = caller;
        this.mapper = mapper;
    }

    @Override
    public McpDiagnosticResult diagnose(User actor, UUID projectId, DiagnoseMcpServerCommand command) {
        if (projectId == null) authorization.requireMcpSettingsEdit(actor);
        else authorization.requireProjectMcpManage(projectId, actor);
        String credential = caller.getHeader(HttpHeaders.AUTHORIZATION);
        if (credential == null || credential.isBlank()) throw new AuthException("User credential required");
        var selection = selections.current();
        var heartbeat = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        var workers = registry.findReadyModelCatalogWorkers(selection.executionProfileKey(), selection.settingsRevision(), heartbeat);
        for (var worker : workers) {
            var endpoint = worker.endpoint();
            if (endpoint.getHost() == null || endpoint.getUserInfo() != null
                    || !("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) continue;
            var target = worker.identity();
            // Forward the draft only. The worker authorizes the caller and resolves saved secrets locally.
            var payload = new WorkerMcpDiagnosticsRequest(target.workerId(), target.incarnationId(),
                    selection.settingsRevision(), projectId, command);
            try {
                var request = WorkerHttpProtocol.request(endpoint.resolve(WorkerMcpDiagnosticsRequest.PATH))
                        .timeout(Duration.ofSeconds(35))
                        .header(HttpHeaders.AUTHORIZATION, credential)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload))).build();
                var response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
                return switch (response.statusCode()) {
                    case 200 -> mapper.readValue(response.body(), McpDiagnosticResult.class);
                    case 401 -> throw new AuthException("Worker session authorization expired");
                    case 403 -> throw new AccessDeniedException("Worker denied access to MCP diagnostics");
                    case 404 -> {
                        if (response.headers().firstValue(WorkerHttpProtocol.VERSION_HEADER)
                                .filter(WorkerHttpProtocol.VERSION::equals).isEmpty()) yield UNAVAILABLE;
                        throw new NotFoundException("MCP server not found");
                    }
                    default -> UNAVAILABLE;
                };
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return UNAVAILABLE;
            } catch (IOException unavailable) {
                // A failed response may follow a successful launch. Do not start the command twice.
                return UNAVAILABLE;
            }
        }
        return UNAVAILABLE;
    }
}
