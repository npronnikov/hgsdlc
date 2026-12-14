package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class McpSettingsResolver {
    private final McpServerSettingsRepository repository;
    private final ObjectMapper objectMapper;

    public McpSettingsResolver(McpServerSettingsRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public EffectiveRegistry resolve() {
        return resolve(null);
    }

    public EffectiveRegistry resolve(UUID projectId) {
        Map<String, ResolvedSetting> enabled = new LinkedHashMap<>();
        Map<String, ResolvedSetting> disabled = new LinkedHashMap<>();
        Map<String, McpServerSettingEntity> effective = new LinkedHashMap<>();
        for (McpServerSettingEntity entity : repository.findGlobal()) {
            effective.put(normalize(entity.getCanonicalName()), entity);
        }
        if (projectId != null) {
            for (McpServerSettingEntity entity : repository.findByProjectId(projectId)) {
                effective.put(normalize(entity.getCanonicalName()), entity);
            }
        }
        for (McpServerSettingEntity entity : effective.values()) {
            String canonicalName = normalize(entity.getCanonicalName());
            ResolvedSetting setting;
            try {
                setting = new ResolvedSetting(
                        canonicalName,
                        entity.getTransport(),
                        readJson(entity.getConfigJson()),
                        readStringList(entity.getRequiredEnvJson())
                );
            } catch (ValidationException ex) {
                continue;
            }
            if (entity.isEnabled()) {
                enabled.put(canonicalName, setting);
            } else {
                disabled.put(canonicalName, setting);
            }
        }
        return new EffectiveRegistry(enabled, disabled);
    }

    private JsonNode readJson(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Stored MCP config is invalid");
        }
    }

    private List<String> readStringList(String json) {
        try {
            String[] values = objectMapper.readValue(json, String[].class);
            return List.copyOf(Arrays.asList(values));
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Stored MCP required_env is invalid");
        }
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    public record EffectiveRegistry(
            Map<String, ResolvedSetting> enabled,
            Map<String, ResolvedSetting> disabled
    ) {
        public Optional<ResolvedSetting> enabled(String name) {
            return Optional.ofNullable(enabled.get(normalize(name)));
        }

        public boolean disabledContains(String name) {
            return disabled.containsKey(normalize(name));
        }
    }

    public record ResolvedSetting(
            String canonicalName,
            ru.hgd.sdlc.domain.settings.mcp.McpTransport transport,
            JsonNode config,
            List<String> requiredEnv
    ) {
        public ResolvedSetting {
            requiredEnv = requiredEnv == null ? List.of() : List.copyOf(requiredEnv);
        }
    }
}
