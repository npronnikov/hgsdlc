package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Route;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.mcp.DiagnoseMcpServerCommand;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticResult;
import ru.hgd.sdlc.application.settings.mcp.McpDiagnosticsService;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.auth.User;

import java.net.InetSocketAddress;
import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class WorkerMcpDiagnosticsRoutingTest {
    @Test
    void forwardsDraftWithCallerCredentialsOnlyToTheCurrentWorker() throws Exception {
        var mapper = new ObjectMapper();
        var user = mock(User.class);
        var project = UUID.randomUUID();
        var command = new DiagnoseMcpServerCommand("demo", mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.invalid/mcp"}}
                """), UUID.randomUUID(), false);
        var identity = new Identity("worker", UUID.randomUUID());
        var session = mock(WorkerRegistrationSession.class);
        when(session.identity()).thenReturn(identity);
        when(session.acceptsWork()).thenReturn(true);
        var selections = mock(RuntimeModelSelection.class);
        when(selections.current()).thenReturn(new Selection("codex", "local", 7));
        var service = mock(McpDiagnosticsService.class);
        var connected = McpDiagnosticResult.connected().withAgent("codex", true);
        when(service.diagnose(user, project, command)).thenReturn(connected);
        var controller = new WorkerMcpDiagnosticsController(session, selections, service);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(WorkerMcpDiagnosticsRequest.PATH, exchange -> {
            try (exchange) {
                if (!"Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                var request = mapper.readValue(exchange.getRequestBody(), WorkerMcpDiagnosticsRequest.class);
                var result = controller.diagnose(request, user);
                byte[] body = mapper.writeValueAsBytes(result.getBody());
                exchange.sendResponseHeaders(result.getStatusCode().value(), body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var registry = mock(WorkerRegistryRepository.class);
            var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            when(registry.findReadyModelCatalogWorkers(eq("local"), eq(7L), any()))
                    .thenReturn(List.of(new Route(identity, endpoint, State.READY)));
            var caller = new MockHttpServletRequest();
            caller.addHeader("Authorization", "Bearer fixture");
            var auth = mock(AuthorizationService.class);
            var client = new WorkerMcpDiagnosticsClient(auth, registry, selections, mock(SettingsRepository.class), caller, mapper);
            assertThat(client.diagnose(user, project, command)).isEqualTo(connected);
            verify(auth).requireProjectMcpManage(project, user);

            when(session.identity()).thenReturn(new Identity("worker", UUID.randomUUID()));
            assertThat(client.diagnose(user, project, command).stage()).isEqualTo("REQUEST_FAILED");
            verify(service, times(1)).diagnose(user, project, command);
        } finally {
            server.stop(0);
        }
    }
}
