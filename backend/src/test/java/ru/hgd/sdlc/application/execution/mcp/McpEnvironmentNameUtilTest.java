package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class McpEnvironmentNameUtilTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void persistedSecretNameUsesSecretId() throws Exception {
        JsonNode secret = objectMapper.readTree("""
                {
                  "kind": "SECRET",
                  "secret_id": "00000000-0000-0000-0000-000000000001"
                }
                """);

        Assertions.assertEquals(
                "MCP_SECRET_00000000000000000000000000000001",
                McpEnvironmentNameUtil.bearerTokenName(secret, "foo-bar")
        );
        Assertions.assertEquals(
                "MCP_SECRET_00000000000000000000000000000001",
                McpEnvironmentNameUtil.headerSecretName(secret, "foo_bar", "X-Api-Key")
        );
    }

    @Test
    void previewSecretNameHashesExactBindingScopeWithoutSecretValue() throws Exception {
        JsonNode firstValue = objectMapper.readTree("{\"kind\":\"SECRET\",\"value\":\"first\"}");
        JsonNode secondValue = objectMapper.readTree("{\"kind\":\"SECRET\",\"value\":\"second\"}");

        String hyphenated = McpEnvironmentNameUtil.bearerTokenName(firstValue, "foo-bar");
        String underscored = McpEnvironmentNameUtil.bearerTokenName(firstValue, "foo_bar");
        String sameScopeDifferentValue = McpEnvironmentNameUtil.bearerTokenName(secondValue, "foo-bar");

        Assertions.assertTrue(hyphenated.matches("MCP_PREVIEW_[A-F0-9]{64}"));
        Assertions.assertNotEquals(hyphenated, underscored);
        Assertions.assertEquals(hyphenated, sameScopeDifferentValue);
        Assertions.assertNotEquals(
                hyphenated,
                McpEnvironmentNameUtil.headerSecretName(firstValue, "foo-bar", "Authorization")
        );
    }
}
