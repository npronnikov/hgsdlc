package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.McpEnvironmentNameUtil;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

@Component
public class McpSecretNameExtractor {
    public List<String> extract(JsonNode config) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        if (config == null || !config.isObject()) {
            return List.of();
        }
        JsonNode environment = config.get("environment");
        if (environment != null && environment.isArray()) {
            environment.forEach(entry -> {
                if (isSecretValue(entry.path("value"))) {
                    add(names, entry.path("name").asText());
                }
            });
        }
        JsonNode authToken = config.path("connection").path("auth").path("token");
        if (isSecretValue(authToken)) {
            add(names, generatedAuthEnvName(config));
        }
        JsonNode headers = config.get("headers");
        if (headers != null && headers.isArray()) {
            headers.forEach(entry -> {
                if (isSecretValue(entry.path("value"))) {
                    add(names, generatedHeaderEnvName(
                            config,
                            entry.path("name").asText(),
                            entry.path("value")
                    ));
                }
            });
        }
        return new ArrayList<>(names);
    }

    private boolean isSecretValue(JsonNode value) {
        return value != null && value.isObject() && "SECRET".equalsIgnoreCase(value.path("kind").asText());
    }

    private void add(LinkedHashSet<String> names, String value) {
        String trimmed = value == null ? "" : value.trim();
        if (!trimmed.isEmpty()) {
            names.add(trimmed);
        }
    }

    private String generatedAuthEnvName(JsonNode config) {
        return McpEnvironmentNameUtil.bearerTokenName(
                config.path("connection").path("auth").path("token"),
                serverName(config)
        );
    }

    private String generatedHeaderEnvName(JsonNode config, String headerName, JsonNode headerValue) {
        return McpEnvironmentNameUtil.headerSecretName(headerValue, serverName(config), headerName);
    }

    private String serverName(JsonNode config) {
        return config.path("server_name").asText("SERVER");
    }
}
