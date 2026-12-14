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
}
