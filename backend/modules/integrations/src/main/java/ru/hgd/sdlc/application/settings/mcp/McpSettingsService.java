package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSecretEntity;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;

@Service
public class McpSettingsService {
    private final McpServerSettingsRepository repository;
    private final McpServerSecretRepository secretRepository;
    private final SecretStorePort secretStore;
    private final ObjectMapper objectMapper;
    private final McpSettingsNormalizer normalizer;
    private final McpSettingsValidator validator;
    private final McpSecretNameExtractor secretNameExtractor;
    private final Clock clock;

    @Autowired
    public McpSettingsService(
            McpServerSettingsRepository repository,
            McpServerSecretRepository secretRepository,
            SecretStorePort secretStore,
            ObjectMapper objectMapper,
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpSecretNameExtractor secretNameExtractor
    ) {
        this(repository, secretRepository, secretStore, objectMapper, normalizer, validator, secretNameExtractor, Clock.systemUTC());
    }

    McpSettingsService(
            McpServerSettingsRepository repository,
            McpServerSecretRepository secretRepository,
            SecretStorePort secretStore,
            ObjectMapper objectMapper,
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpSecretNameExtractor secretNameExtractor,
            Clock clock
    ) {
        this.repository = repository;
        this.secretRepository = secretRepository;
        this.secretStore = secretStore;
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
        JsonNode config = withServerName(command.config(), canonicalName);
        validator.validate(canonicalName, config);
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
        JsonNode config = withServerName(command.config(), canonicalName);
        validator.validate(canonicalName, config);
        McpTransport transport = validator.resolveTransport(config);
        findByScopeAndName(projectId, canonicalName)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new ValidationException("MCP server setting already exists: " + canonicalName);
                });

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
        secretRepository.findByServerId(id).stream()
                .map(McpServerSecretEntity::getSecretRef)
                .filter(Objects::nonNull)
                .forEach(secretStore::delete);
        secretRepository.deleteByServerId(id);
        repository.deleteById(id);
        repository.flush();
    }

    private McpServerSettingEntity requireScoped(UUID id, UUID projectId) {
        return repository.lockById(id)
                .filter(entity -> Objects.equals(entity.getProjectId(), projectId))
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
        JsonNode config = readJson(entity.getConfigJson());
        forEachSecretBinding(config, (bindingKey, value) -> removeResetSecretId(entity.getId(), value));
        return new McpServerSettingRecord(
                entity.getId(),
                entity.getCanonicalName(),
                entity.getDescription(),
                entity.isEnabled(),
                entity.getTransport(),
                config,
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

    private JsonNode withServerName(JsonNode config, String canonicalName) {
        if (config == null || !config.isObject()) {
            return config;
        }
        ObjectNode copy = config.deepCopy();
        copy.put("server_name", canonicalName);
        return copy;
    }

    private JsonNode sanitizeSecrets(UUID serverId, JsonNode config, Instant now, List<McpServerSecretEntity> pendingSecrets) {
        ObjectNode copy = config.deepCopy();
        forEachSecretBinding(copy, (bindingKey, value) -> sanitizeValue(serverId, bindingKey, value, now, pendingSecrets));
        return copy;
    }

    private void forEachSecretBinding(JsonNode config, BiConsumer<String, ObjectNode> consumer) {
        if (config == null || !config.isObject()) {
            return;
        }
        JsonNode environment = config.get("environment");
        if (environment != null && environment.isArray()) {
            environment.forEach(entry -> visitSecret("env:" + entry.path("name").asText(), entry.get("value"), consumer));
        }
        JsonNode auth = config.path("connection").path("auth");
        if (auth.isObject()) {
            visitSecret("auth:bearer", auth.get("token"), consumer);
        }
        JsonNode headers = config.get("headers");
        if (headers != null && headers.isArray()) {
            headers.forEach(header -> visitSecret("header:" + header.path("name").asText(), header.get("value"), consumer));
        }
    }

    private void visitSecret(String bindingKey, JsonNode value, BiConsumer<String, ObjectNode> consumer) {
        if (value instanceof ObjectNode object && "SECRET".equalsIgnoreCase(object.path("kind").asText().trim())) {
            consumer.accept(bindingKey, object);
        }
    }

    private void sanitizeValue(UUID serverId, String bindingKey, ObjectNode valueObject, Instant now, List<McpServerSecretEntity> pendingSecrets) {
        valueObject.put("kind", "SECRET");
        String inlineValue = valueObject.path("value").isTextual() ? valueObject.get("value").asText() : null;
        if (inlineValue != null && !inlineValue.isBlank()) {
            UUID secretId = UUID.randomUUID();
            pendingSecrets.add(McpServerSecretEntity.builder()
                    .id(secretId)
                    .serverId(serverId)
                    .bindingKey(bindingKey)
                    .secretRef(secretStore.store(inlineValue.getBytes(StandardCharsets.UTF_8)))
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
            McpServerSecretEntity secret = secretRepository.findById(secretId)
                    .filter(existing -> serverId.equals(existing.getServerId()))
                    .orElseThrow(() -> new ValidationException("MCP secret_id does not belong to this server"));
            if (secret.getSecretRef() == null) {
                throw new ValidationException("MCP secret value must be re-entered for binding '" + bindingKey + "'");
            }
        }
        valueObject.remove("value");
    }

    private void removeResetSecretId(UUID serverId, ObjectNode value) {
        value.put("kind", "SECRET");
        value.remove("value");
        if (!value.hasNonNull("secret_id")) {
            return;
        }
        try {
            UUID id = UUID.fromString(value.get("secret_id").asText());
            boolean configured = secretRepository.findById(id)
                    .filter(secret -> serverId.equals(secret.getServerId()))
                    .map(McpServerSecretEntity::getSecretRef)
                    .isPresent();
            if (configured) {
                return;
            }
        } catch (IllegalArgumentException ex) {
            // Invalid retained metadata cannot provide a configured secret.
        }
        value.remove("secret_id");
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
