package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.util.ArrayList;
import java.util.List;

/** Secret references and their agent environment names, shared by Run and MCP diagnostics. */
public record McpSecretBinding(String key, String environmentName, JsonNode value) {
    public static List<McpSecretBinding> from(String ref, JsonNode config) {
        List<McpSecretBinding> bindings = new ArrayList<>();
        var environment = config.path("environment");
        if (environment.isArray()) {
            for (var entry : environment) {
                var value = entry.path("value");
                if (isSecret(value)) {
                    String name = entry.path("name").asText();
                    bindings.add(new McpSecretBinding("env:" + name, name, value));
                }
            }
        }
        var auth = config.path("connection").path("auth");
        var token = auth.path("token");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText()) && isSecret(token)) {
            bindings.add(new McpSecretBinding("auth:bearer", McpEnvironmentNameUtil.bearerTokenName(token, ref), token));
        }
        var headers = config.path("headers");
        if (headers.isArray()) {
            for (var entry : headers) {
                var value = entry.path("value");
                if (isSecret(value)) {
                    String name = entry.path("name").asText();
                    bindings.add(new McpSecretBinding("header:" + name, McpEnvironmentNameUtil.headerSecretName(value, ref, name), value));
                }
            }
        }
        return bindings;
    }

    private static boolean isSecret(JsonNode value) {
        return value.isObject() && "SECRET".equalsIgnoreCase(value.path("kind").asText());
    }

    public boolean appliesTo(McpTransport transport) {
        return key.startsWith("env:") ? transport == McpTransport.STDIO : transport == McpTransport.HTTP;
    }

    public String secretId() {
        return value.path("secret_id").asText("");
    }
}
