package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class McpConnectionTestServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final McpConnectionChecker checker = Mockito.mock(McpConnectionChecker.class);
    private final McpServerSettingsRepository settingsRepository = Mockito.mock(McpServerSettingsRepository.class);
    private final McpServerSecretRepository secretRepository = Mockito.mock(McpServerSecretRepository.class);
    private final McpConnectionTestService service = new McpConnectionTestService(
            new McpSettingsNormalizer(), new McpSettingsValidator(), checker, objectMapper,
            settingsRepository, secretRepository);

    @Test
    void stdioConfigRejectedForConnectionTest() throws Exception {
        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.test(
                "local",
                objectMapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"npx\"}}")
        ));
        Assertions.assertTrue(ex.getMessage().contains("HTTP"));
        Mockito.verifyNoInteractions(checker);
    }

    @Test
    void plainBearerAndHeadersArePassedToChecker() throws Exception {
        Mockito.when(checker.check(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.LEGACY, "2025-06-18"));

        McpConnectionCheckResult result = service.test("docs", objectMapper.readTree("""
                {
                  "connection": {
                    "type": "STREAMABLE_HTTP",
                    "url": "https://mcp.example.com/mcp",
                    "auth": { "type": "BEARER", "token": { "kind": "PLAIN", "value": "secret-token" } }
                  },
                  "headers": [
                    { "name": "X-Mode", "value": { "kind": "PLAIN", "value": "readonly" } }
                  ]
                }
                """));

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(checker).check(url.capture(), headers.capture());
        Assertions.assertEquals("https://mcp.example.com/mcp", url.getValue());
        Assertions.assertEquals("Bearer secret-token", headers.getValue().get("Authorization"));
        Assertions.assertEquals("readonly", headers.getValue().get("X-Mode"));
    }

    @Test
    void secretReferenceRequiresSavedSecret() throws Exception {
        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.test(
                "docs",
                objectMapper.readTree("""
                        {
                          "connection": {
                            "type": "STREAMABLE_HTTP",
                            "url": "https://mcp.example.com/mcp",
                            "auth": { "type": "BEARER", "token": { "kind": "SECRET", "secret_id": "00000000-0000-0000-0000-000000000001" } }
                          }
                        }
                        """)
        ));
        Assertions.assertTrue(ex.getMessage().contains("secret"));
    }

    @Test
    void inlineSecretValueIsAvailableBeforeSaving() throws Exception {
        Mockito.when(checker.check(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.LEGACY, "2024-11-05"));

        McpConnectionCheckResult result = service.test("docs", objectMapper.readTree("""
                {
                  "connection": {
                    "type": "STREAMABLE_HTTP",
                    "url": "https://mcp.gitverse.ru",
                    "auth": { "type": "BEARER", "token": { "kind": "SECRET", "value": "new-token" } }
                  }
                }
                """));

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        Mockito.verify(checker).check(Mockito.eq("https://mcp.gitverse.ru"),
                Mockito.eq(Map.of("Authorization", "Bearer new-token")));
        Mockito.verifyNoInteractions(settingsRepository, secretRepository);
    }

    @Test
    void storedSecretIsResolvedForOwnedServer() throws Exception {
        UUID serverId = UUID.randomUUID();
        UUID secretId = UUID.randomUUID();
        Mockito.when(settingsRepository.findById(serverId))
                .thenReturn(Optional.of(McpServerSettingEntity.builder().id(serverId).build()));
        Mockito.when(secretRepository.findById(secretId))
                .thenReturn(Optional.of(McpServerSecretEntity.builder()
                        .id(secretId).serverId(serverId).secretValue("saved-token").build()));
        Mockito.when(checker.check(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(McpConnectionCheckResult.ok(McpConnectionCheckResult.Mode.LEGACY, "2024-11-05"));

        McpConnectionCheckResult result = service.test("gitverse", objectMapper.readTree("""
                {
                  "connection": {
                    "type": "STREAMABLE_HTTP",
                    "url": "https://mcp.gitverse.ru",
                    "auth": { "type": "BEARER", "token": { "kind": "SECRET", "secret_id": "%s" } }
                  }
                }
                """.formatted(secretId)), serverId, null);

        Assertions.assertEquals(McpConnectionCheckResult.Status.OK, result.status());
        Mockito.verify(checker).check(Mockito.eq("https://mcp.gitverse.ru"),
                Mockito.eq(Map.of("Authorization", "Bearer saved-token")));
    }

    @Test
    void storedSecretFromAnotherServerIsRejected() throws Exception {
        UUID serverId = UUID.randomUUID();
        UUID secretId = UUID.randomUUID();
        Mockito.when(settingsRepository.findById(serverId))
                .thenReturn(Optional.of(McpServerSettingEntity.builder().id(serverId).build()));
        Mockito.when(secretRepository.findById(secretId))
                .thenReturn(Optional.of(McpServerSecretEntity.builder()
                        .id(secretId).serverId(UUID.randomUUID()).secretValue("other-token").build()));

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.test(
                "gitverse",
                objectMapper.readTree("""
                        {
                          "connection": {
                            "type": "STREAMABLE_HTTP",
                            "url": "https://mcp.gitverse.ru",
                            "auth": { "type": "BEARER", "token": { "kind": "SECRET", "secret_id": "%s" } }
                          }
                        }
                        """.formatted(secretId)), serverId, null));

        Assertions.assertTrue(ex.getMessage().contains("does not belong"));
        Mockito.verifyNoInteractions(checker);
    }

    @Test
    void storedSecretRequiresMatchingProjectScope() throws Exception {
        UUID serverId = UUID.randomUUID();
        UUID secretId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        Mockito.when(settingsRepository.findById(serverId))
                .thenReturn(Optional.of(McpServerSettingEntity.builder()
                        .id(serverId).projectId(UUID.randomUUID()).build()));

        Assertions.assertThrows(NotFoundException.class, () -> service.test(
                "gitverse",
                objectMapper.readTree("""
                        {
                          "connection": {
                            "type": "STREAMABLE_HTTP",
                            "url": "https://mcp.gitverse.ru",
                            "auth": { "type": "BEARER", "token": { "kind": "SECRET", "secret_id": "%s" } }
                          }
                        }
                        """.formatted(secretId)), serverId, projectId));

        Mockito.verifyNoInteractions(secretRepository, checker);
    }
}
