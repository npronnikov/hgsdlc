package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.mcp.McpSecretBinding;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Service
public class McpSettingsService {
    private final McpServerSettingsRepository repository;
    private final McpServerSecretRepository secretRepository;
    private final ObjectMapper objectMapper;
    private final McpSettingsNormalizer normalizer;
    private final McpSettingsValidator validator;
    private final McpSecretNameExtractor secretNameExtractor;
    private final Clock clock;

    @Autowired
    public McpSettingsService(
            McpServerSettingsRepository repository,
            McpServerSecretRepository secretRepository,
            ObjectMapper objectMapper,
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpSecretNameExtractor secretNameExtractor
    ) {
        this(repository, secretRepository, objectMapper, normalizer, validator, secretNameExtractor, Clock.systemUTC());
    }

    McpSettingsService(
            McpServerSettingsRepository repository,
            McpServerSecretRepository secretRepository,
            ObjectMapper objectMapper,
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpSecretNameExtractor secretNameExtractor,
            Clock clock
    ) {
        this.repository = repository;
        this.secretRepository = secretRepository;
        this.objectMapper = objectMapper;
        this.normalizer = normalizer;
        this.validator = validator;
        this.secretNameExtractor = secretNameExtractor;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<McpServerSettingRecord> list() {
        return repository.findGlobal().stream()
                .sorted(Comparator.comparing(McpServerSettingEntity::getCanonicalName))
                .map(this::toRecord)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<McpServerSettingRecord> listForProject(UUID projectId) {
        return java.util.stream.Stream.concat(repository.findGlobal().stream(), repository.findByProjectId(projectId).stream())
                .sorted(Comparator.comparing(McpServerSettingEntity::getCanonicalName))
                .map(this::toRecord)
                .toList();
    }

    @Transactional
    public McpServerSettingRecord create(CreateMcpServerSettingCommand command, User actor) {
        return create(null, command, actor);
    }

    @Transactional
    public McpServerSettingRecord create(UUID projectId, CreateMcpServerSettingCommand command, User actor) {
        String canonicalName = normalizer.normalizeCanonicalName(command.canonicalName());
        JsonNode config = validator.validate(canonicalName, command.config());
        McpTransport transport = validator.resolveTransport(config);
        findByScopeAndName(projectId, canonicalName).ifPresent(existing -> {
            throw new ValidationException("MCP server setting already exists: " + canonicalName);
        });

        Instant now = Instant.now(clock);
        UUID id = UUID.randomUUID();
        List<McpServerSecretEntity> pendingSecrets = new ArrayList<>();
        JsonNode sanitizedConfig = sanitizeSecrets(id, config, now, pendingSecrets);
        List<String> requiredEnv = secretNameExtractor.extract(sanitizedConfig);
        McpServerSettingEntity entity = McpServerSettingEntity.builder()
                .id(id)
                .projectId(projectId)
                .canonicalName(canonicalName)
                .description(trimToNull(command.description()))
                .enabled(command.enabled())
                .transport(transport)
                .configJson(writeJson(sanitizedConfig))
                .requiredEnvJson(writeJson(requiredEnv))
                .createdBy(actorName(actor))
                .createdAt(now)
                .updatedBy(actorName(actor))
                .updatedAt(now)
                .resourceVersion(0L)
                .build();
        McpServerSettingEntity saved = repository.save(entity);
        pendingSecrets.forEach(secretRepository::save);
        secretRepository.flush();
        return toRecord(saved);
    }

    @Transactional
    public McpServerSettingRecord update(UUID id, UpdateMcpServerSettingCommand command, User actor) {
        return update(null, id, command, actor);
    }

    @Transactional
    public McpServerSettingRecord update(UUID projectId, UUID id, UpdateMcpServerSettingCommand command, User actor) {
        McpServerSettingEntity entity = requireScoped(id, projectId);
        requireResourceVersion(command.resourceVersion(), entity);
        String canonicalName = normalizer.normalizeCanonicalName(command.canonicalName());
        JsonNode config = validator.validate(canonicalName, command.config());
        McpTransport transport = validator.resolveTransport(config);
        findByScopeAndName(projectId, canonicalName)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new ValidationException("MCP server setting already exists: " + canonicalName);
                });

        // Saving a changed endpoint first must not bypass the same check during diagnostics.
        if (transport == McpTransport.HTTP) {
            var saved = new McpSavedSecrets(id, readJson(entity.getConfigJson()), config, secretRepository);
            for (var binding : McpSecretBinding.from(canonicalName, config)) {
                if (binding.value().path("value").asText("").isBlank()) saved.requireActive(binding);
            }
        }
        entity.setCanonicalName(canonicalName);
        entity.setDescription(trimToNull(command.description()));
        entity.setEnabled(command.enabled());
        entity.setTransport(transport);
        List<McpServerSecretEntity> pendingSecrets = new ArrayList<>();
        JsonNode sanitizedConfig = sanitizeSecrets(id, config, Instant.now(clock), pendingSecrets);
        entity.setConfigJson(writeJson(sanitizedConfig));
        entity.setRequiredEnvJson(writeJson(secretNameExtractor.extract(sanitizedConfig)));
        entity.setUpdatedBy(actorName(actor));
        entity.setUpdatedAt(Instant.now(clock));
        McpServerSettingEntity saved = repository.save(entity);
        pendingSecrets.forEach(secretRepository::save);
        secretRepository.flush();
        repository.flush();
        return toRecord(saved);
    }

    @Transactional
    public McpServerSettingRecord setEnabled(UUID id, boolean enabled, Long resourceVersion, User actor) {
        return setEnabled(null, id, enabled, resourceVersion, actor);
    }

    @Transactional
    public McpServerSettingRecord setEnabled(UUID projectId, UUID id, boolean enabled, Long resourceVersion, User actor) {
        McpServerSettingEntity entity = requireScoped(id, projectId);
        requireResourceVersion(resourceVersion, entity);
        entity.setEnabled(enabled);
        entity.setUpdatedBy(actorName(actor));
        entity.setUpdatedAt(Instant.now(clock));
        McpServerSettingEntity saved = repository.save(entity);
        repository.flush();
        return toRecord(saved);
    }

    @Transactional
    public void delete(UUID id, Long resourceVersion) {
        delete(null, id, resourceVersion);
    }

    @Transactional
    public void delete(UUID projectId, UUID id, Long resourceVersion) {
        McpServerSettingEntity entity = requireScoped(id, projectId);
        requireResourceVersion(resourceVersion, entity);
        secretRepository.deleteByServerId(id);
        repository.deleteById(id);
        repository.flush();
    }

    private McpServerSettingEntity requireScoped(UUID id, UUID projectId) {
        return repository.findById(id)
                .filter(entity -> java.util.Objects.equals(entity.getProjectId(), projectId))
                .orElseThrow(() -> new NotFoundException("MCP server setting not found: " + id));
    }

    private java.util.Optional<McpServerSettingEntity> findByScopeAndName(UUID projectId, String canonicalName) {
        return projectId == null
                ? repository.findByCanonicalName(canonicalName)
                : repository.findByProjectIdAndCanonicalName(projectId, canonicalName);
    }

    private void requireResourceVersion(Long expected, McpServerSettingEntity entity) {
        if (expected == null || !expected.equals(entity.getResourceVersion())) {
            throw new ConflictException("resource_version mismatch");
        }
    }

    private McpServerSettingRecord toRecord(McpServerSettingEntity entity) {
        return new McpServerSettingRecord(
                entity.getId(),
                entity.getCanonicalName(),
                entity.getDescription(),
                entity.isEnabled(),
                entity.getTransport(),
                readJson(entity.getConfigJson()),
                readStringList(entity.getRequiredEnvJson()),
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedBy(),
                entity.getUpdatedAt(),
                entity.getResourceVersion() == null ? 0L : entity.getResourceVersion(),
                entity.getProjectId()
        );
    }

    private JsonNode readJson(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Stored MCP config is invalid");
        }
    }

    private JsonNode sanitizeSecrets(UUID serverId, JsonNode config, Instant now, List<McpServerSecretEntity> pendingSecrets) {
        ObjectNode copy = config.deepCopy();
        sanitizeEnvironmentSecrets(serverId, copy.get("environment"), now, pendingSecrets);
        JsonNode auth = copy.path("connection").path("auth");
        if (auth.isObject()) {
            sanitizeValue(serverId, "auth:bearer", auth.get("token"), now, pendingSecrets);
        }
        JsonNode headers = copy.get("headers");
        if (headers != null && headers.isArray()) {
            headers.forEach(header -> sanitizeValue(
                    serverId,
                    "header:" + header.path("name").asText(),
                    header.get("value"),
                    now,
                    pendingSecrets
            ));
        }
        return copy;
    }

    private void sanitizeEnvironmentSecrets(UUID serverId, JsonNode environment, Instant now, List<McpServerSecretEntity> pendingSecrets) {
        if (environment == null || !environment.isArray()) {
            return;
        }
        environment.forEach(entry -> sanitizeValue(
                serverId,
                "env:" + entry.path("name").asText(),
                entry.get("value"),
                now,
                pendingSecrets
        ));
    }

    private void sanitizeValue(UUID serverId, String bindingKey, JsonNode value, Instant now, List<McpServerSecretEntity> pendingSecrets) {
        if (value == null || !value.isObject() || !"SECRET".equalsIgnoreCase(value.path("kind").asText())) {
            return;
        }
        ObjectNode valueObject = (ObjectNode) value;
        String inlineValue = valueObject.hasNonNull("value") ? valueObject.get("value").asText() : null;
        if (inlineValue != null && !inlineValue.isBlank()) {
            UUID secretId = UUID.randomUUID();
            pendingSecrets.add(McpServerSecretEntity.builder()
                    .id(secretId)
                    .serverId(serverId)
                    .bindingKey(bindingKey)
                    .secretValue(inlineValue)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            valueObject.put("secret_id", secretId.toString());
        } else if (valueObject.hasNonNull("secret_id")) {
            UUID secretId;
            try {
                secretId = UUID.fromString(valueObject.get("secret_id").asText());
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("MCP secret_id is invalid");
            }
            boolean owned = secretRepository.findById(secretId)
                    .map(secret -> serverId.equals(secret.getServerId()))
                    .orElse(false);
            if (!owned) {
                throw new ValidationException("MCP secret_id does not belong to this server");
            }
        }
        valueObject.remove("value");
    }

    private List<String> readStringList(String json) {
        try {
            String[] values = objectMapper.readValue(json, String[].class);
            return List.copyOf(Arrays.asList(values));
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Stored MCP required_env is invalid");
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("MCP setting JSON serialization failed");
        }
    }

    private String actorName(User actor) {
        return actor == null || actor.getUsername() == null ? "system" : actor.getUsername();
    }

    private String trimToNull(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
