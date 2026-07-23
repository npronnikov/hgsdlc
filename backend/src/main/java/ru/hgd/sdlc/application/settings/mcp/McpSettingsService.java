package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.settings.mcp.McpServerSettingEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

@Service
public class McpSettingsService {
    private final McpServerSettingsRepository repository;
    private final ObjectMapper objectMapper;
    private final McpSettingsNormalizer normalizer;
    private final McpSettingsValidator validator;
    private final McpRequiredEnvExtractor requiredEnvExtractor;
    private final Clock clock;

    @Autowired
    public McpSettingsService(
            McpServerSettingsRepository repository,
            ObjectMapper objectMapper,
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpRequiredEnvExtractor requiredEnvExtractor
    ) {
        this(repository, objectMapper, normalizer, validator, requiredEnvExtractor, Clock.systemUTC());
    }

    McpSettingsService(
            McpServerSettingsRepository repository,
            ObjectMapper objectMapper,
            McpSettingsNormalizer normalizer,
            McpSettingsValidator validator,
            McpRequiredEnvExtractor requiredEnvExtractor,
            Clock clock
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.normalizer = normalizer;
        this.validator = validator;
        this.requiredEnvExtractor = requiredEnvExtractor;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<McpServerSettingRecord> list() {
        return repository.findAll().stream()
                .sorted(Comparator.comparing(McpServerSettingEntity::getCanonicalName))
                .map(this::toRecord)
                .toList();
    }

    @Transactional
    public McpServerSettingRecord create(CreateMcpServerSettingCommand command, User actor) {
        String canonicalName = normalizer.normalizeCanonicalName(command.canonicalName());
        validator.validate(canonicalName, command.transport(), command.config());
        repository.findByCanonicalName(canonicalName).ifPresent(existing -> {
            throw new ValidationException("MCP server setting already exists: " + canonicalName);
        });

        Instant now = Instant.now(clock);
        List<String> requiredEnv = requiredEnvExtractor.extract(command.transport(), command.config());
        McpServerSettingEntity entity = McpServerSettingEntity.builder()
                .id(UUID.randomUUID())
                .canonicalName(canonicalName)
                .description(trimToNull(command.description()))
                .enabled(command.enabled())
                .transport(command.transport())
                .configJson(writeJson(command.config()))
                .requiredEnvJson(writeJson(requiredEnv))
                .createdBy(actorName(actor))
                .createdAt(now)
                .updatedBy(actorName(actor))
                .updatedAt(now)
                .resourceVersion(0L)
                .build();
        return toRecord(repository.save(entity));
    }

    @Transactional
    public McpServerSettingRecord update(UUID id, UpdateMcpServerSettingCommand command, User actor) {
        McpServerSettingEntity entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("MCP server setting not found: " + id));
        requireResourceVersion(command.resourceVersion(), entity);
        String canonicalName = normalizer.normalizeCanonicalName(command.canonicalName());
        validator.validate(canonicalName, command.transport(), command.config());
        repository.findByCanonicalName(canonicalName)
                .filter(existing -> !existing.getId().equals(id))
                .ifPresent(existing -> {
                    throw new ValidationException("MCP server setting already exists: " + canonicalName);
                });

        entity.setCanonicalName(canonicalName);
        entity.setDescription(trimToNull(command.description()));
        entity.setEnabled(command.enabled());
        entity.setTransport(command.transport());
        entity.setConfigJson(writeJson(command.config()));
        entity.setRequiredEnvJson(writeJson(requiredEnvExtractor.extract(command.transport(), command.config())));
        entity.setUpdatedBy(actorName(actor));
        entity.setUpdatedAt(Instant.now(clock));
        McpServerSettingEntity saved = repository.save(entity);
        repository.flush();
        return toRecord(saved);
    }

    @Transactional
    public McpServerSettingRecord setEnabled(UUID id, boolean enabled, Long resourceVersion, User actor) {
        McpServerSettingEntity entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("MCP server setting not found: " + id));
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
        McpServerSettingEntity entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("MCP server setting not found: " + id));
        requireResourceVersion(resourceVersion, entity);
        repository.deleteById(id);
        repository.flush();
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
                entity.getResourceVersion() == null ? 0L : entity.getResourceVersion()
        );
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
