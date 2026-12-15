package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.shared.ValidationException;

class McpSettingsValidatorTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final McpSettingsValidator validator = new McpSettingsValidator();

    @Test
    void rejectsUnknownTopLevelFields() throws Exception {
        JsonNode config = objectMapper.readTree("""
                { "connection": { "type": "LOCAL_COMMAND", "command": "npx" }, "unexpected": true }
                """);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.validate("github", config)
        );

        Assertions.assertTrue(ex.getMessage().contains("unexpected"));
    }

    @Test
    void rejectsInvalidCanonicalName() throws Exception {
        JsonNode config = objectMapper.readTree("""
                { "connection": { "type": "LOCAL_COMMAND", "command": "npx" } }
                """);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.validate("../github", config)
        );

        Assertions.assertTrue(ex.getMessage().contains("canonical_name"));
    }

    @Test
    void acceptsProjectRootCwdPlaceholder() throws Exception {
        JsonNode config = objectMapper.readTree("""
                { "connection": { "type": "LOCAL_COMMAND", "command": "npx", "cwd": "${PROJECT_ROOT}/tools" } }
                """);

        Assertions.assertDoesNotThrow(() -> validator.validate("github", config));
    }

    @Test
    void acceptsCustomConnectionFields() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": {
                    "type": "LOCAL_COMMAND",
                    "command": "npx",
                    "timeout": "30"
                  }
                }
                """);

        Assertions.assertDoesNotThrow(() -> validator.validate("github", config));
    }

    @Test
    void rejectsConfiguredSecretFlag() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                  "environment": [
                    {
                      "name": "GITHUB_TOKEN",
                      "value": {
                        "kind": "SECRET",
                        "configured": true
                      }
                    }
                  ]
                }
                """);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.validate("github", config)
        );

        Assertions.assertTrue(ex.getMessage().contains("configured"));
    }

    @Test
    void acceptsStreamableHttpConnection() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": {
                    "type": "STREAMABLE_HTTP",
                    "url": "https://mcp.example.com/mcp",
                    "auth": { "type": "NONE" }
                  }
                }
                """);

        Assertions.assertDoesNotThrow(() -> validator.validate("docs", config));
        Assertions.assertEquals(ru.hgd.sdlc.domain.settings.mcp.McpTransport.STREAMABLE_HTTP,
                validator.resolveTransport(config));
    }

    @Test
    void rejectsStreamableHttpWithoutUrl() throws Exception {
        JsonNode config = objectMapper.readTree("""
                { "connection": { "type": "STREAMABLE_HTTP", "auth": { "type": "NONE" } } }
                """);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.validate("docs", config)
        );

        Assertions.assertTrue(ex.getMessage().contains("url"));
    }
}
