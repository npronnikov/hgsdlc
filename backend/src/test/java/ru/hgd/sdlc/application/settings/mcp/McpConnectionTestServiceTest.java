package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Map;

class McpConnectionTestServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final McpConnectionChecker checker = Mockito.mock(McpConnectionChecker.class);
    private final McpConnectionTestService service = new McpConnectionTestService(
            new McpSettingsNormalizer(), new McpSettingsValidator(), checker, objectMapper);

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
}
