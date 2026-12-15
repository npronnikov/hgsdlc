package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Health-check подключения к удалённому MCP-серверу из формы настроек (без сохранения).
 * Поддерживает только PLAIN-значения токена/заголовков: SECRET-ссылки требуют
 * сохранённого секрета и в preview-режиме недоступны.
 */
@Service
public class McpConnectionTestService {

    private final McpSettingsNormalizer normalizer;
    private final McpSettingsValidator validator;
    private final McpConnectionChecker checker;
    private final ObjectMapper objectMapper;

    public McpConnectionTestService(
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpConnectionChecker checker,
            ObjectMapper objectMapper
    ) {
        this.normalizer = normalizer;
        this.validator = validator;
        this.checker = checker;
        this.objectMapper = objectMapper;
    }

    public McpConnectionCheckResult test(String canonicalName, JsonNode config) {
        String normalizedName = normalizer.normalizeCanonicalName(canonicalName);
        JsonNode withName = withServerName(config, normalizedName);
        validator.validate(normalizedName, withName);
        McpTransport transport = validator.resolveTransport(withName);
        if (transport == McpTransport.STDIO) {
            throw new ValidationException("Test connection is available only for HTTP and Streamable HTTP servers");
        }
        JsonNode connection = withName.path("connection");
        String url = connection.path("url").asText();
        Map<String, String> headers = new LinkedHashMap<>();
        JsonNode auth = connection.path("auth");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText())) {
            headers.put("Authorization", "Bearer " + plainValue(auth.path("token"), "connection.auth.token"));
        }
        JsonNode configHeaders = withName.path("headers");
        if (configHeaders.isArray()) {
            for (JsonNode entry : configHeaders) {
                headers.put(entry.path("name").asText(),
                        plainValue(entry.path("value"), "headers." + entry.path("name").asText()));
            }
        }
        return checker.check(url, headers);
    }

    private String plainValue(JsonNode value, String field) {
        String kind = value.path("kind").asText();
        if ("SECRET".equalsIgnoreCase(kind)) {
            throw new ValidationException(field
                    + " references a secret; save the server first or use a plain value for the preview check");
        }
        String text = value.path("value").asText(null);
        if (text == null || text.isBlank()) {
            throw new ValidationException(field + " value is required for the connection test");
        }
        return text;
    }

    private JsonNode withServerName(JsonNode config, String canonicalName) {
        if (config == null || !config.isObject()) {
            return config;
        }
        ObjectNode copy = config.deepCopy();
        copy.put("server_name", canonicalName);
        return copy;
    }
}
