package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.auth.GlobalRole;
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
    final User actor = User.builder().enabled(true).build();
    final User admin = User.builder().enabled(true).globalRole(GlobalRole.ADMIN).build();
    final ObjectMapper mapper = new ObjectMapper();
    final McpServerSettingsRepository servers = mock(McpServerSettingsRepository.class);
    final McpServerSecretRepository secrets = mock(McpServerSecretRepository.class);
    final McpDiagnosticsPort port = mock(McpDiagnosticsPort.class);
    final McpDiagnosticsService service = new McpDiagnosticsService(
            mock(McpDiagnosticsService.ProjectMcpAccess.class), servers, secrets, new McpSettingsValidator(), mapper, port);

    @ParameterizedTest
    @CsvSource({
            "https://example.test/mcp, http://example.test/mcp, bearer, false, false",
            "https://example.test/mcp, https://other.test/mcp, header, false, false",
            "https://example.test/mcp, https://example.test:8443/mcp, bearer, false, false",
            "https://example.test/mcp, https://EXAMPLE.test:443/other, header, false, true",
            "https://example.test/api/${TENANT}, https://example.test/mcp, bearer, false, true",
            "https://example.test/api/${TENANT}, https://other.test/mcp, bearer, false, false",
            "https://example.test/mcp, https://other.test/mcp, bearer, true, true",
            "https://example.test/mcp, https://other.test/mcp, header, true, true",
            "https://пример.рф/mcp, https://пример.рф/mcp, bearer, false, true",
            "http://mcp_server:8080/mcp, http://mcp_server:8080/other, header, false, true",
            "http://mcp_server:8080/mcp, http://mcp_other:8080/mcp, header, false, false"
    })
    void diagnosticHttpCredentialsFollowEndpointOrigin(String storedUrl, String url, String binding,
                                                       boolean fresh, boolean allowed) {
        UUID id = UUID.randomUUID(), project = UUID.randomUUID(), secretId = UUID.randomUUID();
        var config = mapper.createObjectNode();
        var connection = config.putObject("connection").put("type", "REMOTE_ENDPOINT").put("url", storedUrl);
        var credential = binding.equals("bearer")
                ? connection.putObject("auth").put("type", "BEARER").putObject("token")
                : config.putArray("headers").addObject().put("name", "X-Token").putObject("value");
        credential.put("kind", "SECRET").put("secret_id", secretId.toString());
        var stored = config.toString().replace("\"BEARER\"", "\" bearer \"")
                .replace("\"SECRET\"", "\" secret \"").replace("\"X-Token\"", "\" X-Token \"");
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id)
                .projectId(project).configJson(stored).build()));
        when(secrets.findById(secretId)).thenReturn(Optional.of(McpServerSecretEntity.builder()
                .serverId(id).bindingKey(binding.equals("bearer") ? "auth:bearer" : "header:X-Token").secretRef("fixture-ref").build()));
        when(secrets.resolve(secretId)).thenReturn(Optional.of("stored"));
        when(port.diagnose(eq("demo"), any(), anyMap(), any())).thenAnswer(call -> {
            Map<String, String> resolvedSecrets = call.getArgument(2);
            assertThat(resolvedSecrets).isEqualTo(Map.of(binding.equals("bearer") ? "auth:bearer" : "header:X-Token",
                    fresh ? "fresh" : "stored"));
            return McpDiagnosticResult.connected();
        });
        connection.put("url", url);
        if (fresh) credential.put("value", "fresh");
        var result = service.diagnose(actor, project, new DiagnoseMcpServerCommand("demo", config, id));
        assertThat(result.success()).isEqualTo(allowed);
        if (!allowed) {
            assertThat(result.stage()).isEqualTo("CONFIGURATION");
            assertThat(result.errorCode()).isEqualTo("NEW_SECRET_REQUIRED");
            assertThat(result.error()).isNull();
            verifyNoInteractions(port, secrets);
        }
        if (fresh) verifyNoInteractions(secrets);
    }

    @Test
    void dropsDisabledBearerBeforePassingDraftToWorker() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo.test/mcp",
                 "auth":{"type":" none ","token":{"kind":"SECRET","value":"unused"}}}}
                """);
        when(port.diagnose(eq("demo"), any(), anyMap(), any())).thenAnswer(call -> {
            var setting = call.getArgument(1, McpRunSnapshot.Setting.class);
            assertThat(setting.config().at("/connection/auth/token").isMissingNode()).isTrue();
            assertThat(call.getArgument(2, Map.class)).isEmpty();
            return McpDiagnosticResult.connected();
        });
        var command = new DiagnoseMcpServerCommand("demo", config, null);
        assertThat(service.diagnose(actor, UUID.randomUUID(), command).success()).isTrue();
        verifyNoInteractions(secrets);
    }

    @Test
    void plainBearerIsPassedToTheAgentUnchanged() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://original.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"PLAIN","value":"plain-text"}}}}
                """);
        when(port.diagnose(eq("demo"), any(), anyMap(), any())).thenAnswer(call -> {
            assertThat(call.getArgument(2, Map.class)).isEmpty();
            var setting = call.getArgument(1, McpRunSnapshot.Setting.class);
            assertThat(setting.config().get("connection")).isEqualTo(config.get("connection"));
            return McpDiagnosticResult.connected();
        });
        var command = new DiagnoseMcpServerCommand("demo", config, null);
        assertThat(service.diagnose(actor, UUID.randomUUID(), command).success()).isTrue();
        config.withObject("/connection").put("httpUrl", "https://other.test/mcp");
        assertThat(service.diagnose(actor, UUID.randomUUID(), command).errorCode()).isEqualTo("AMBIGUOUS_URL");
        verifyNoInteractions(secrets);
    }

    @Test
    void rejectsInactiveOrReboundSecretOnTheSameServer() throws Exception {
        UUID id = UUID.randomUUID(), project = UUID.randomUUID(), secretId = UUID.randomUUID();
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/",
                 "auth":{"type":"BEARER","token":{"kind":"SECRET","secret_id":"%s"}}}}
                """.formatted(secretId));
        when(secrets.findById(secretId)).thenReturn(Optional.of(McpServerSecretEntity.builder()
                .serverId(id).bindingKey("auth:bearer").secretRef("fixture-ref").build()));
        when(secrets.resolve(secretId)).thenReturn(Optional.of("old-token"));
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).projectId(project)
                .configJson(config.toString().replace(secretId.toString(), UUID.randomUUID().toString())).build()));
        when(port.diagnose(anyString(), any(), anyMap(), any()))
                .thenReturn(McpDiagnosticResult.connected());

        var result = service.diagnose(actor, project, new DiagnoseMcpServerCommand("demo", config, id));
        assertThat(result.stage()).isEqualTo("CONFIGURATION");
        verifyNoInteractions(port, secrets);
    }

    @Test
    void freshHeadersRemainIndependentEvenWhenTheyReplaceTheSameSecretId() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/mcp"},
                 "headers":[{"name":"X-One","value":{"kind":"SECRET","secret_id":"%1$s","value":"first"}},
                            {"name":"X-Two","value":{"kind":"SECRET","secret_id":"%1$s","value":"second"}}]}
                """.formatted(UUID.randomUUID()));
        when(port.diagnose(eq("demo"), any(), anyMap(), any())).thenAnswer(call -> {
            var setting = call.getArgument(1, McpRunSnapshot.Setting.class);
            assertThat(setting.requiredEnv()).isEmpty();
            assertThat(setting.config().at("/headers/0/value").has("value")).isFalse();
            assertThat(setting.config().at("/headers/1/value").has("value")).isFalse();
            Map<String, String> resolvedSecrets = call.getArgument(2);
            assertThat(resolvedSecrets).isEqualTo(Map.of("header:X-One", "first", "header:X-Two", "second"));
            return McpDiagnosticResult.connected();
        });

        assertThat(service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("demo", config, null))
                .success()).isTrue();
        verifyNoInteractions(secrets);
    }

    @Test
    void duplicateEnvironmentNamesAreRejectedBeforeRunningDiagnostics() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"demo"},
                 "environment":[{"name":"TOKEN","value":{"kind":"SECRET","value":"one"}},
                                {"name":"TOKEN","value":{"kind":"SECRET","value":"two"}}]}
                """);
        when(port.diagnose(anyString(), any(), anyMap(), any()))
                .thenReturn(McpDiagnosticResult.connected());
        var result = service.diagnose(admin, null, new DiagnoseMcpServerCommand("demo", config, null));
        assertThat(result.stage()).isEqualTo("CONFIGURATION");
        verifyNoInteractions(port);
    }

    @Test
    void allowsLiteralDollarInNonAdminHttpConfigForAgentsWithoutBareVariableExpansion() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/?$filter=active",
                               "description":"Costs $X per call"},
                 "headers":[{"name":"X-Label","value":{"kind":"PLAIN","value":"Price $USD"}}]}
                """);
        when(port.diagnose(anyString(), any(), anyMap(), any()))
                .thenReturn(McpDiagnosticResult.connected());
        var result = service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("demo", config, null));
        assertThat(result.success()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"${TOKEN}", "${TOKEN:-fallback}", "{env:TOKEN}", "{file:secret}"})
    void rejectsExplicitSubstitutionInPlainHeader(String expression) throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/"},
                 "headers":[{"name":"X-Label","value":{"kind":"PLAIN","value":"%s"}}]}
                """.formatted(expression));
        var result = service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("demo", config, null));
        assertThat(result.stage()).isEqualTo("CONFIGURATION");
        verifyNoInteractions(port);
    }

    @Test
    void nestedWorkingDirectoryIsUnsupportedOnlyForDiagnostics() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"LOCAL_COMMAND","command":"demo","cwd":"${PROJECT_ROOT}/tools"}}
                """);
        var result = service.diagnose(admin, null, new DiagnoseMcpServerCommand("demo", config, null));
        verifyNoInteractions(port, secrets);
        assertThat(result.stage()).isEqualTo("UNSUPPORTED");
        assertThat(result.errorCode()).isEqualTo("UNSUPPORTED_CWD");

        config.withObject("/connection").put("cwd", " ${PROJECT_ROOT} ");
        when(port.diagnose(eq("demo"), any(), anyMap(), any())).thenReturn(McpDiagnosticResult.connected());
        assertThat(service.diagnose(admin, null, new DiagnoseMcpServerCommand("demo", config, null)).success()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SECRET", " secret "})
    void removesInlineSecretsBeforeCallingAgent(String kind) throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://example.test/mcp",
                 "auth":{"type":"BEARER","token":{"kind":"%s","value":"token-fixture"}}},
                 "headers":[{"name":"X-Key","value":{"kind":"SECRET","value":"header-fixture"}}]}
                """.formatted(kind));
        when(port.diagnose(eq("demo"), any(), anyMap(), any())).thenAnswer(call -> {
            var setting = call.getArgument(1, McpRunSnapshot.Setting.class);
            Map<String, String> resolvedSecrets = call.getArgument(2);
            assertThat(resolvedSecrets).isEqualTo(Map.of("auth:bearer", "token-fixture", "header:X-Key", "header-fixture"));
            for (var pointer : List.of("/connection/auth/token", "/headers/0/value")) {
                var value = setting.config().at(pointer);
                assertThat(value.path("kind").asText()).isEqualTo("SECRET");
                assertThat(value.has("value")).isFalse();
            }
            return McpDiagnosticResult.connected();
        });
        assertThat(service.diagnose(actor, UUID.randomUUID(),
                new DiagnoseMcpServerCommand("demo", config, null)).success()).isTrue();
        assertThat(config.at("/connection/auth/token/kind").asText()).isEqualTo(kind);
    }

    @ParameterizedTest
    @ValueSource(strings = {"env:TOKEN", "env:PREVIOUS_NAME"})
    void resolvesOwnedSecretOutsideConfigWithoutPersistingDraft(String originalKey) throws Exception {
        UUID id = UUID.randomUUID(), secretId = UUID.randomUUID();
        when(secrets.findById(secretId)).thenReturn(Optional.of(McpServerSecretEntity.builder()
                .serverId(id).bindingKey(originalKey).secretRef("fixture-ref").build()));
        when(secrets.resolve(secretId)).thenReturn(Optional.of("fixture-token"));
        var config = mapper.valueToTree(Map.of("connection", Map.of("type", "LOCAL_COMMAND", "command", "demo"),
                "environment", List.of(Map.of("name", "TOKEN", "value", Map.of("kind", "SECRET", "secret_id", secretId.toString())))));
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).configJson(config.toString()).build()));
        when(port.diagnose(anyString(), any(), anyMap(), any())).thenAnswer(call -> {
            var resolved = call.getArgument(1, ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot.Setting.class).config();
            assertThat(resolved.path("server_name").asText()).isEqualTo("demo");
            assertThat(resolved.at("/environment/0/value").has("value")).isFalse();
            assertThat(call.getArgument(2, Map.class)).containsEntry("env:TOKEN", "fixture-token");
            return McpDiagnosticResult.connected();
        });

        var result = service.diagnose(admin, null, new DiagnoseMcpServerCommand("demo", config, id));
        assertThat(result.success()).isTrue();
        assertThat(mapper.writeValueAsString(result)).doesNotContain("fixture-token");
        assertThat(config.at("/environment/0/value").has("value")).isFalse();
        verify(servers, never()).save(any());
        verify(secrets, never()).save(any());
    }

    @Test
    void anotherProjectIsBusyUntilTheCurrentCheckCompletes() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo/mcp"}}
                """);
        var first = new DiagnoseMcpServerCommand("demo", config, null);
        var next = new DiagnoseMcpServerCommand("other", config, null);
        UUID project = UUID.randomUUID();
        when(port.diagnose(anyString(), any(), anyMap(), any()))
                .thenAnswer(call -> {
                    if ("demo".equals(call.getArgument(0))) {
                        assertThat(service.diagnose(actor, project, next).stage()).isEqualTo("BUSY");
                    }
                    return McpDiagnosticResult.connected();
                });

        assertThat(service.diagnose(admin, null, first).success()).isTrue();
        assertThat(service.diagnose(actor, project, next).success()).isTrue();
    }

    @Test
    void rejectsSecretsFromOtherServersAndNeverConnects() throws Exception {
        UUID id = UUID.randomUUID(), secretId = UUID.randomUUID();
        when(secrets.findById(secretId)).thenReturn(Optional.of(McpServerSecretEntity.builder().serverId(UUID.randomUUID()).secretRef("fixture-ref").build()));
        when(secrets.resolve(secretId)).thenReturn(Optional.of("foreign"));
        var config = mapper.valueToTree(Map.of("connection", Map.of("type", "LOCAL_COMMAND", "command", "node"), "environment", List.of(Map.of("name", "TOKEN", "value", Map.of("kind", "SECRET", "secret_id", secretId.toString())))));
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).configJson(config.toString()).build()));
        assertThat(service.diagnose(admin, null, new DiagnoseMcpServerCommand("test", config, id)).success()).isFalse();
        verifyNoInteractions(port);
    }

    @Test
    void rejectsCrossProjectAndProjectServerThroughGlobalEndpoint() {
        UUID id = UUID.randomUUID();
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id).projectId(UUID.randomUUID()).build()));
        assertThatThrownBy(() -> service.diagnose(actor, UUID.randomUUID(), new DiagnoseMcpServerCommand("test", mapper.createObjectNode(), id))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.diagnose(admin, null, new DiagnoseMcpServerCommand("test", mapper.createObjectNode(), id))).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(port, secrets);
    }

    @Test
    void projectCheckCannotTargetAReadOnlyGlobalServer() throws Exception {
        var id = UUID.randomUUID();
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://demo/mcp"}}
                """);
        when(servers.findById(id)).thenReturn(Optional.of(McpServerSettingEntity.builder().id(id)
                .canonicalName("global").configJson(config.toString()).build()));
        when(port.diagnose(anyString(), any(), anyMap(), any()))
                .thenReturn(McpDiagnosticResult.connected());
        var command = new DiagnoseMcpServerCommand("global", config, id);
        assertThatThrownBy(() -> service.diagnose(actor, UUID.randomUUID(), command)).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(port, secrets);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Authorization", "aUThORIZation", " x-api-key "})
    void ambiguousHeadersNeverReachTheAgent(String duplicate) {
        var config = mapper.createObjectNode();
        var auth = config.putObject("connection").put("type", "REMOTE_ENDPOINT").put("url", "https://demo/")
                .putObject("auth").put("type", "BEARER");
        auth.putObject("token").put("kind", "SECRET").put("value", "token");
        var headers = config.putArray("headers");
        for (String name : List.of("X-Api-Key", duplicate)) {
            headers.addObject().put("name", name).putObject("value").put("kind", "PLAIN").put("value", "other");
        }
        when(port.diagnose(anyString(), any(), anyMap(), any()))
                .thenReturn(McpDiagnosticResult.connected());
        var result = service.diagnose(admin, null, new DiagnoseMcpServerCommand("demo", config, null));
        assertThat(result.errorCode()).isEqualTo("HEADER_CONFLICT");
        verifyNoInteractions(port);
    }

    @Test
    void projectManagersCannotUseAgentConnectionExtensionsOrFileInterpolation() throws Exception {
        var config = mapper.readTree("""
                {"connection":{"type":"REMOTE_ENDPOINT","url":"https://host/mcp","custom":"agent option"}}
                """);
        UUID projectId = UUID.randomUUID();
        assertThat(service.diagnose(actor, projectId, new DiagnoseMcpServerCommand("test", config, null)).stage())
                .isEqualTo("CONFIGURATION");
        ((com.fasterxml.jackson.databind.node.ObjectNode) config.path("connection")).remove("custom");
        ((com.fasterxml.jackson.databind.node.ObjectNode) config.path("connection")).put("url", "https://host/{file:secret}");
        assertThat(service.diagnose(actor, projectId, new DiagnoseMcpServerCommand("test", config, null)).stage())
                .isEqualTo("CONFIGURATION");
        verifyNoInteractions(port);
    }
}
