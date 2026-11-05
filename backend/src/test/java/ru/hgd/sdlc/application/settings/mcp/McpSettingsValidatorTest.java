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

    // V09: canonical_name 255 (mcp_config.canonical_name) — ровно на лимите проходит
    @Test
    void acceptsCanonicalNameAtLimit() throws Exception {
        JsonNode config = objectMapper.readTree("""
                { "connection": { "type": "LOCAL_COMMAND", "command": "npx" } }
                """);
        Assertions.assertDoesNotThrow(() -> validator.validate("a".repeat(255), config));
    }

    @Test
    void rejectsCanonicalNameOverLimitWithViolation() throws Exception {
        JsonNode config = objectMapper.readTree("""
                { "connection": { "type": "LOCAL_COMMAND", "command": "npx" } }
                """);
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> validator.validate("a".repeat(256), config));
        Assertions.assertEquals("max_length", ex.getViolations().get(0).code());
        Assertions.assertEquals("/canonical_name", ex.getViolations().get(0).path());
    }

    // V09: итоговый SECRET binding key "env:"+name ≤ 512 (mcp_config_secret.binding_key)
    @Test
    void acceptsEnvSecretBindingKeyAtLimit() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                  "environment": [
                    { "name": "%s", "value": { "kind": "SECRET", "secret_id": "s1" } }
                  ]
                }
                """.formatted("A".repeat(508)));
        Assertions.assertDoesNotThrow(() -> validator.validate("github", config));
    }

    @Test
    void rejectsEnvSecretBindingKeyOverLimit() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                  "environment": [
                    { "name": "%s", "value": { "kind": "SECRET", "secret_id": "s1" } }
                  ]
                }
                """.formatted("A".repeat(509)));
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> validator.validate("github", config));
        Assertions.assertEquals("max_length", ex.getViolations().get(0).code());
        Assertions.assertEquals("/environment/0/name", ex.getViolations().get(0).path());
    }

    @Test
    void rejectsHeaderSecretBindingKeyOverLimit() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": { "type": "REMOTE_ENDPOINT", "url": "https://example.com/mcp" },
                  "headers": [
                    { "name": "%s", "value": { "kind": "SECRET", "secret_id": "s1" } }
                  ]
                }
                """.formatted("h".repeat(506)));
        ValidationException ex = Assertions.assertThrows(ValidationException.class,
                () -> validator.validate("github", config));
        Assertions.assertEquals("max_length", ex.getViolations().get(0).code());
        Assertions.assertEquals("/headers/0/name", ex.getViolations().get(0).path());
    }

    @Test
    void plainValuesAreNotBoundBySecretKeyLimit() throws Exception {
        JsonNode config = objectMapper.readTree("""
                {
                  "connection": { "type": "LOCAL_COMMAND", "command": "npx" },
                  "environment": [
                    { "name": "%s", "value": { "kind": "PLAIN", "value": "x" } }
                  ]
                }
                """.formatted("A".repeat(600)));
        Assertions.assertDoesNotThrow(() -> validator.validate("github", config));
    }
}
