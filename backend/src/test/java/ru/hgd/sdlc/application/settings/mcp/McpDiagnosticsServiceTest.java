package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class McpDiagnosticsServiceTest {
    final User actor = mock(User.class);
    final ObjectMapper mapper = new ObjectMapper();
    final McpServerSettingsRepository servers = mock(McpServerSettingsRepository.class);
    final McpServerSecretRepository secrets = mock(McpServerSecretRepository.class);
    final McpDiagnosticsPort port = mock(McpDiagnosticsPort.class);
    final McpDiagnosticsService service = new McpDiagnosticsService(mock(AuthorizationService.class), servers, secrets, new McpSettingsValidator(), mapper, port);

    @Test
    void resolvesOwnedSecretOutsideConfigAndReturnsAgentOutputToAdmin() throws Exception {
        when(actor.hasGlobalRole(ru.hgd.sdlc.domain.auth.GlobalRole.ADMIN)).thenReturn(true);
        UUID id = UUID.randomUUID(), secretId = UUID.randomUUID();
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).build()));
        when(secrets.findById(secretId)).thenReturn(Optional.of(McpServerSecretEntity.builder()
                .serverId(id).secretValue("fixture-token").build()));
        var config = mapper.valueToTree(Map.of("connection", Map.of("type", "LOCAL_COMMAND", "command", "demo"),
                "environment", List.of(Map.of("name", "TOKEN", "value", Map.of("kind", "SECRET", "secret_id", secretId.toString())))));
        when(port.diagnose(anyString(), any(), anyMap(), anyBoolean(), eq(false), any())).thenAnswer(call -> {
            var resolved = call.getArgument(1, ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot.Setting.class).config();
            assertThat(resolved.path("server_name").asText()).isEqualTo("demo");
            assertThat(resolved.at("/environment/0/value").has("value")).isFalse();
            assertThat(call.getArgument(2, Map.class)).containsEntry("TOKEN", "fixture-token");
            return McpDiagnosticResult.failure("AGENT_STATUS", "Agent diagnostic timeout").withAgentResponse("qwen", "TOKEN=fixture-token");
        });

        var result = service.diagnose(actor, null, new DiagnoseMcpServerCommand("demo", config, id, false));
        assertThat(result.output()).isEqualTo("TOKEN=fixture-token");
        assertThat(config.at("/environment/0/value").has("value")).isFalse();
        verify(servers, never()).save(any());
        verify(secrets, never()).save(any());
    }

    @Test
    void rejectsSecretsFromOtherServersAndNeverConnects() throws Exception {
        UUID id = UUID.randomUUID(), secretId = UUID.randomUUID();
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).build()));
        when(secrets.findById(secretId)).thenReturn(Optional.of(McpServerSecretEntity.builder().serverId(UUID.randomUUID()).secretValue("foreign").build()));
        var config = mapper.valueToTree(Map.of("connection", Map.of("type", "LOCAL_COMMAND", "command", "node"), "environment", List.of(Map.of("name", "TOKEN", "value", Map.of("kind", "SECRET", "secret_id", secretId.toString())))));
        assertThat(service.diagnose(actor, null, new DiagnoseMcpServerCommand("test", config, id, false)).success()).isFalse();
        verifyNoInteractions(port);
    }

    @Test
    void rejectsCrossProjectAndProjectServerThroughGlobalEndpoint() {
        UUID id = UUID.randomUUID();
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).projectId(UUID.randomUUID()).build()));
        assertThatThrownBy(() -> service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("test", mapper.createObjectNode(), id, false))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.diagnose(actor, null, new DiagnoseMcpServerCommand("test", mapper.createObjectNode(), id, false))).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(port, secrets);
    }

    @Test
    void inheritedGlobalServerUsesStoredConfigRatherThanCallerEndpoint() throws Exception {
        UUID id = UUID.randomUUID();
        String stored = "{\"connection\":{\"type\":\"REMOTE_ENDPOINT\",\"url\":\"https://trusted/mcp\"}}";
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).canonicalName("global").configJson(stored).build()));
        when(port.diagnose(anyString(), any(), anyMap(), anyBoolean(), eq(false), any())).thenAnswer(call -> {
            assertThat(call.getArgument(1, ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot.Setting.class).config().at("/connection/url").asText()).isEqualTo("https://trusted/mcp");
            return McpDiagnosticResult.success(0);
        });
        assertThat(service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("global", mapper.readTree(stored.replace("trusted", "untrusted")), id, false)).success()).isTrue();
    }

    @Test
    void projectManagerSeesPendingWithoutAdministratorApprovalAction() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo/mcp"}}
                """);
        when(port.diagnose(eq("demo"), any(), anyMap(), eq(false), eq(false), any()))
                .thenReturn(McpDiagnosticResult.approvalRequired("pending").withAgentResponse("gigacode", "internal"));
        var result = service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("demo", config, null, false));
        assertThat(result.stage()).isEqualTo("APPROVAL");
        assertThat(result.approvalAvailable()).isFalse();
        assertThat(result.output()).isNull();
    }

    @Test
    void approvalUsesOnlyTheInheritedConfigurationReviewedByTheAdministrator() throws Exception {
        UUID id = UUID.randomUUID(), projectId = UUID.randomUUID();
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://reviewed/mcp"}}
                """);
        when(actor.hasGlobalRole(ru.hgd.sdlc.domain.auth.GlobalRole.ADMIN)).thenReturn(true);
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id)
                .canonicalName("global").configJson(config.toString()).build()));
        when(port.diagnose(eq("global"), any(), anyMap(), eq(true), eq(true), any()))
                .thenReturn(McpDiagnosticResult.success(1));
        var command = new DiagnoseMcpServerCommand("global", config, id, true);
        assertThat(service.diagnose(actor, projectId, command).toolCount()).isEqualTo(1);

        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id)
                .canonicalName("global").configJson(config.toString().replace("reviewed", "changed")).build()));
        assertThat(service.diagnose(actor, projectId, command).stage()).isEqualTo("CONFIGURATION");
        verify(port).diagnose(eq("global"), any(), anyMap(), eq(true), eq(true), any());
        verifyNoMoreInteractions(port);
    }

    @Test
    void projectManagersCannotUseAgentConnectionExtensionsOrFileInterpolation() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/mcp","custom":"agent option"}}
                """);
        UUID projectId = UUID.randomUUID();
        assertThat(service.diagnose(actor, projectId, new DiagnoseMcpServerCommand("test", config, null, false)).stage())
                .isEqualTo("CONFIGURATION");
        ((com.fasterxml.jackson.databind.node.ObjectNode) config.path("connection")).remove("custom");
        ((com.fasterxml.jackson.databind.node.ObjectNode) config.path("connection")).put("url", "https://host/{file:secret}");
        assertThat(service.diagnose(actor, projectId, new DiagnoseMcpServerCommand("test", config, null, false)).stage())
                .isEqualTo("CONFIGURATION");
        verifyNoInteractions(port);
    }
}
