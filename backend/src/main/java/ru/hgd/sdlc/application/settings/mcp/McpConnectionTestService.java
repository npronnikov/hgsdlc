package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Health-check подключения к удалённому MCP-серверу из формы настроек.
 * Поддерживает inline-значения и секреты, принадлежащие сохранённому серверу.
 */
@Service
public class McpConnectionTestService {

    private final McpSettingsNormalizer normalizer;
    private final McpSettingsValidator validator;
    private final McpConnectionChecker checker;
    private final ObjectMapper objectMapper;
    private final McpServerSettingsRepository settingsRepository;
    private final McpServerSecretRepository secretRepository;

    public McpConnectionTestService(
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpConnectionChecker checker,
            ObjectMapper objectMapper,
            McpServerSettingsRepository settingsRepository,
            McpServerSecretRepository secretRepository
    ) {
        this.normalizer = normalizer;
        this.validator = validator;
        this.checker = checker;
        this.objectMapper = objectMapper;
        this.settingsRepository = settingsRepository;
        this.secretRepository = secretRepository;
    }

    public McpConnectionCheckResult test(String canonicalName, JsonNode config) {
        return test(canonicalName, config, null, null);
    }

    public McpConnectionCheckResult test(String canonicalName, JsonNode config, UUID serverId, UUID projectId) {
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
            headers.put("Authorization", "Bearer "
                    + resolveValue(auth.path("token"), "connection.auth.token", serverId, projectId));
        }
        JsonNode configHeaders = withName.path("headers");
        if (configHeaders.isArray()) {
            for (JsonNode entry : configHeaders) {
                headers.put(entry.path("name").asText(), resolveValue(
                        entry.path("value"), "headers." + entry.path("name").asText(), serverId, projectId));
            }
        }
        return checker.check(url, headers);
    }

    private String resolveValue(JsonNode value, String field, UUID serverId, UUID projectId) {
        String inlineValue = value.path("value").asText(null);
        if (inlineValue != null && !inlineValue.isBlank()) {
            return inlineValue;
        }
        if ("SECRET".equalsIgnoreCase(value.path("kind").asText())) {
            return storedSecretValue(value, field, serverId, projectId);
        }
        throw new ValidationException(field + " value is required for the connection test");
    }

    private String storedSecretValue(JsonNode value, String field, UUID serverId, UUID projectId) {
        if (serverId == null) {
            throw new ValidationException(field + " references a stored secret; server_id is required");
        }
        settingsRepository.findById(serverId)
                .filter(server -> Objects.equals(server.getProjectId(), projectId))
                .orElseThrow(() -> new NotFoundException("MCP server setting not found: " + serverId));
        UUID secretId;
        try {
            secretId = UUID.fromString(value.path("secret_id").asText());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(field + " secret_id is invalid");
        }
        return secretRepository.findById(secretId)
                .filter(secret -> serverId.equals(secret.getServerId()))
                .map(secret -> secret.getSecretValue())
                .orElseThrow(() -> new ValidationException(field + " secret_id does not belong to this server"));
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
