package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionCheckResult;
import ru.hgd.sdlc.application.settings.mcp.McpConnectionChecker;
import ru.hgd.sdlc.application.settings.mcp.McpServerSecretRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Health-check удалённых MCP-серверов для preflight запуска рана.
 * Кэширует результат по canonical_name на короткое окно, чтобы повторные
 * preflight не дёргали внешний сервер. Секреты auth/headers разрешаются
 * из хранилища — в отличие от preview-проверки здесь они доступны.
 */
@Service
public class McpPreflightHealthChecker {

    static final Duration CACHE_TTL = Duration.ofSeconds(60);

    private final McpConnectionChecker checker;
    private final McpServerSecretRepository secretRepository;
    private final Clock clock;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    @Autowired
    public McpPreflightHealthChecker(McpConnectionChecker checker, McpServerSecretRepository secretRepository) {
        this(checker, secretRepository, Clock.systemUTC());
    }

    McpPreflightHealthChecker(McpConnectionChecker checker, McpServerSecretRepository secretRepository, Clock clock) {
        this.checker = checker;
        this.secretRepository = secretRepository;
        this.clock = clock;
    }

    /** @return null для STDIO (проверка не требуется) или кэшированный/свежий результат. */
    public McpConnectionCheckResult check(McpSettingsResolver.ResolvedSetting setting) {
        if (setting == null || setting.transport() == McpTransport.STDIO) {
            return null;
        }
        String key = setting.canonicalName();
        Instant now = Instant.now(clock);
        CacheEntry cached = cache.get(key);
        if (cached != null && Duration.between(cached.checkedAt, now).compareTo(CACHE_TTL) < 0) {
            return cached.result;
        }
        McpConnectionCheckResult result = doCheck(setting);
        cache.put(key, new CacheEntry(now, result));
        return result;
    }

    private McpConnectionCheckResult doCheck(McpSettingsResolver.ResolvedSetting setting) {
        JsonNode config = setting.config();
        String url = config.path("connection").path("url").asText();
        Map<String, String> headers = new LinkedHashMap<>();
        JsonNode auth = config.path("connection").path("auth");
        if ("BEARER".equalsIgnoreCase(auth.path("type").asText())) {
            String token = resolveValue(auth.path("token"));
            if (token != null) {
                headers.put("Authorization", "Bearer " + token);
            }
        }
        JsonNode configHeaders = config.path("headers");
        if (configHeaders.isArray()) {
            for (JsonNode entry : configHeaders) {
                String value = resolveValue(entry.path("value"));
                if (value != null) {
                    headers.put(entry.path("name").asText(), value);
                }
            }
        }
        return checker.check(url, headers);
    }

    private String resolveValue(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) {
            return null;
        }
        if ("SECRET".equalsIgnoreCase(value.path("kind").asText())) {
            String secretId = value.path("secret_id").asText(null);
            if (secretId == null || secretId.isBlank()) {
                return value.path("value").asText(null);
            }
            try {
                return secretRepository.findById(UUID.fromString(secretId))
                        .map(secret -> secret.getSecretValue())
                        .orElse(null);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return value.path("value").asText(null);
    }

    private record CacheEntry(Instant checkedAt, McpConnectionCheckResult result) {
    }
}
