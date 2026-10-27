package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Управление конфигурациями адаптеров: строковый ID type@name, YAML как единственное
 * представление, секрет через SecretStore (в БД — только opaque ref), test connection
 * без запуска job. Callback-режим запрещён без публичного base URL и флага inbound.
 */
@Service
public class ExternalAdapterConfigService {

    private static final Pattern ID_PATTERN =
            Pattern.compile("^[a-z][a-z0-9_-]{1,63}@[a-z0-9][a-z0-9_-]{1,127}$");

    private final ExternalAdapterConfigRepository configRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalHttpTransportPort transport;
    private final SecretStorePort secretStore;
    private final ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository apiKeyRepository;
    private final ExternalGateProperties properties;

    public ExternalAdapterConfigService(
            ExternalAdapterConfigRepository configRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalHttpTransportPort transport,
            SecretStorePort secretStore,
            ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository apiKeyRepository,
            ExternalGateProperties properties) {
        this.configRepository = configRepository;
        this.bindingRepository = bindingRepository;
        this.providerRegistry = providerRegistry;
        this.transport = transport;
        this.secretStore = secretStore;
        this.apiKeyRepository = apiKeyRepository;
        this.properties = properties;
    }

    public record CreateCommand(
            UUID teamId,
            String id,
            String providerType,
            String displayName,
            String configYaml,
            String secretValue,
            boolean activate,
            ExternalGateCompletionMode completionMode,
            Integer completionTimeoutSeconds,
            Integer pollIntervalSeconds,
            UUID callbackApiKeyId
    ) {
    }

    public record UpdateCommand(
            String displayName,
            String configYaml,
            String secretValue,
            ExternalAdapterStatus status,
            ExternalGateCompletionMode completionMode,
            Integer completionTimeoutSeconds,
            Integer pollIntervalSeconds,
            UUID callbackApiKeyId
    ) {
    }

    public record TestConnectionResult(boolean ok, String code, String message, String jobInfo) {
    }

    public List<ExternalAdapterConfigEntity> listByTeam(java.util.UUID teamId) {
        return configRepository.findByTeamId(teamId);
    }

    public ExternalAdapterConfigEntity get(String id) {
        return configRepository.findById(id)
                .orElseThrow(() -> new ValidationException("Adapter not found: " + id));
    }

    public ExternalAdapterConfigEntity create(CreateCommand command) {
        if (command.id() == null || command.id().isBlank()) {
            throw new ValidationException("Adapter id is required");
        }
        String id = command.id().trim().toLowerCase(Locale.ROOT);
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new ValidationException("Adapter id must look like type@unique_name (lowercase, digits, _ -)");
        }
        String providerType = command.providerType() == null ? "" : command.providerType().trim().toLowerCase(Locale.ROOT);
        if (!id.startsWith(providerType + "@")) {
            throw new ValidationException("Adapter id must start with '" + providerType + "@'");
        }
        if (!providerRegistry.supports(providerType)) {
            throw new ValidationException("Unsupported provider type: " + providerType);
        }
        if (command.displayName() == null || command.displayName().isBlank()) {
            throw new ValidationException("Display name is required");
        }
        if (command.secretValue() == null || command.secretValue().isBlank()) {
            throw new ValidationException("Secret value (API token) is required");
        }
        ExternalGateProviderPort.ProviderConfig config = providerRegistry.require(providerType)
                .parseAndValidate(command.configYaml());
        ExternalGateCompletionMode completionMode = normalizeCompletionMode(
                command.completionMode(), command.pollIntervalSeconds() != null || command.completionTimeoutSeconds() != null);
        int timeout = normalizeTimeout(command.completionTimeoutSeconds());
        int pollInterval = normalizePollInterval(command.pollIntervalSeconds());
        validateCompletionModeAvailability(completionMode, timeout, pollInterval);
        UUID callbackApiKeyId = normalizeCallbackApiKey(completionMode, command.callbackApiKeyId());
        if (configRepository.findById(id).isPresent()) {
            // JPA save с существующим id = merge: молча перезаписал бы конфиг и
            // секрет ЧУЖОЙ команды (teamId в command не сверяется со строкой)
            throw new ValidationException("Adapter already exists: " + id);
        }

        Instant now = Instant.now();
        String secretRef = secretStore.store(command.secretValue().getBytes(StandardCharsets.UTF_8));
        ExternalAdapterConfigEntity entity = ExternalAdapterConfigEntity.builder()
                .id(id)
                .teamId(command.teamId())
                .providerType(providerType)
                .displayName(command.displayName().trim())
                .configYaml(command.configYaml())
                .configSha256(sha256(command.configYaml()))
                .secretRef(secretRef)
                .completionMode(completionMode)
                .completionTimeoutSeconds(timeout)
                .pollIntervalSeconds(pollInterval)
                .callbackApiKeyId(callbackApiKeyId)
                .status(command.activate() ? ExternalAdapterStatus.ACTIVE : ExternalAdapterStatus.UNVERIFIED)
                .createdAt(now)
                .updatedAt(now)
                .build();
        try {
            return configRepository.save(entity);
        } catch (RuntimeException ex) {
            // адаптер не создан — секрет не должен переживать неудачную вставку
            deleteSecretQuietly(secretRef);
            // уникальны и id, и (team, provider_type, display_name) — называем оба,
            // иначе конфликт display name маскируется под «id уже занят»
            throw ex instanceof DataIntegrityViolationException
                    ? new ValidationException("Adapter already exists (id or team display name): "
                    + id + " / " + entity.getDisplayName())
                    : ex;
        }
    }

    public ExternalAdapterConfigEntity update(String id, UpdateCommand command) {
        ExternalAdapterConfigEntity entity = get(id);
        ExternalGateProviderPort.ProviderConfig config = providerRegistry.require(entity.getProviderType())
                .parseAndValidate(command.configYaml() == null ? entity.getConfigYaml() : command.configYaml());
        if (command.configYaml() != null) {
            entity.setConfigYaml(command.configYaml());
            entity.setConfigSha256(sha256(command.configYaml()));
        }
        if (command.displayName() != null && !command.displayName().isBlank()) {
            entity.setDisplayName(command.displayName().trim());
        }
        // Ротация секрета: старый удаляем только после успешного сохранения —
        // неудачный save оставил бы адаптер со ссылкой на удалённый секрет
        String replacedSecretRef = null;
        if (command.secretValue() != null && !command.secretValue().isBlank()) {
            replacedSecretRef = entity.getSecretRef();
            entity.setSecretRef(secretStore.store(command.secretValue().getBytes(StandardCharsets.UTF_8)));
        }
        ExternalGateCompletionMode effectiveMode = command.completionMode() != null
                ? command.completionMode() : entity.getCompletionMode();
        int effectiveTimeout = command.completionTimeoutSeconds() != null
                ? command.completionTimeoutSeconds() : entity.getCompletionTimeoutSeconds();
        int effectivePollInterval = command.pollIntervalSeconds() != null
                ? command.pollIntervalSeconds() : entity.getPollIntervalSeconds();
        validateCompletionModeAvailability(effectiveMode, effectiveTimeout, effectivePollInterval);
        // при смене режима без явного ключа в команде — наследуем ключ сущности
        UUID effectiveCallbackApiKeyId = command.callbackApiKeyId() != null
                ? normalizeCallbackApiKey(effectiveMode, command.callbackApiKeyId())
                : (command.completionMode() != null
                        ? normalizeCallbackApiKey(effectiveMode, entity.getCallbackApiKeyId())
                        : entity.getCallbackApiKeyId());
        entity.setCompletionMode(effectiveMode);
        entity.setCompletionTimeoutSeconds(effectiveTimeout);
        entity.setPollIntervalSeconds(effectivePollInterval);
        entity.setCallbackApiKeyId(effectiveCallbackApiKeyId);
        if (command.status() != null) {
            entity.setStatus(command.status());
        }
        entity.setUpdatedAt(Instant.now());
        ExternalAdapterConfigEntity saved;
        try {
            saved = configRepository.save(entity);
        } catch (DataIntegrityViolationException ex) {
            if (replacedSecretRef != null) {
                deleteSecretQuietly(entity.getSecretRef());
                entity.setSecretRef(replacedSecretRef);
            }
            throw new ValidationException("Adapter display name already used: " + command.displayName());
        }
        if (replacedSecretRef != null) {
            deleteSecretQuietly(replacedSecretRef);
        }
        return saved;
    }

    public void delete(String id) {
        get(id);
        if (bindingRepository.existsByAdapterId(id)) {
            throw new ValidationException("Adapter has run bindings and cannot be deleted; disable it instead");
        }
        ExternalAdapterConfigEntity entity = get(id);
        secretStore.delete(entity.getSecretRef());
        configRepository.deleteById(id);
    }

    /** Cleanup best-effort: сбой удаления не должен маскировать исходную ошибку. */
    private void deleteSecretQuietly(String reference) {
        try {
            secretStore.delete(reference);
        } catch (RuntimeException ex) {
            // секрет останется в хранилище без ссылки — утечка терпима, ссылка не битая
        }
    }

    /** Безопасный GET метаданных job: не запускает job и не раскрывает секрет. */
    public TestConnectionResult testConnection(String id) {
        ExternalAdapterConfigEntity entity = get(id);
        ExternalGateProviderPort provider = providerRegistry.require(entity.getProviderType());
        ExternalGateProviderPort.ProviderConfig config = provider.parseAndValidate(entity.getConfigYaml());
        String secret = resolveSecretValue(entity);
        ExternalGateProviderPort.ExternalGateHttpRequest request =
                provider.buildTestConnectionRequest(config, secret);
        try {
            ExternalGateProviderPort.ExternalGateHttpResponse response =
                    transport.execute(request, properties.getHttpTimeout());
            if (response.statusCode() == 200) {
                String jobName = null;
                try {
                    jobName = new com.fasterxml.jackson.databind.ObjectMapper()
                            .readTree(response.body()).path("name").asText(null);
                } catch (Exception ignored) {
                    // метаданные не критичны
                }
                return new TestConnectionResult(true, "OK", "Connected", jobName);
            }
            if (response.statusCode() == 401 || response.statusCode() == 403) {
                return new TestConnectionResult(false, "AUTH_FAILURE",
                        "Credentials rejected (HTTP " + response.statusCode() + ")", null);
            }
            if (response.statusCode() == 404) {
                return new TestConnectionResult(false, "JOB_NOT_FOUND", "Job not found: check job.path", null);
            }
            return new TestConnectionResult(false, "UNEXPECTED_RESPONSE",
                    "HTTP " + response.statusCode(), null);
        } catch (ExternalHttpTransportPort.ExternalGateTransportException ex) {
            return new TestConnectionResult(false, "UNREACHABLE", ex.getMessage(), null);
        }
    }

    /** Значение секрета для dispatch: сбой хранилища — техническая ошибка гейта. */
    public String resolveSecretValue(ExternalAdapterConfigEntity entity) {
        try {
            return new String(secretStore.resolve(entity.getSecretRef()), StandardCharsets.UTF_8);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("SECRET_UNAVAILABLE: " + ex.getMessage(), ex);
        }
    }

    private static ExternalGateCompletionMode normalizeCompletionMode(
            ExternalGateCompletionMode mode, boolean anyCompletionFieldPresent) {
        if (mode != null) {
            return mode;
        }
        return anyCompletionFieldPresent ? ExternalGateCompletionMode.CALLBACK : ExternalGateCompletionMode.POLLING;
    }

    private static int normalizeTimeout(Integer seconds) {
        if (seconds == null) {
            return 2700;
        }
        if (seconds < 60 || seconds > 24 * 60 * 60) {
            throw new ValidationException("completion_timeout_seconds must be between 1m and 24h");
        }
        return seconds;
    }

    private static int normalizePollInterval(Integer seconds) {
        if (seconds == null) {
            return 10;
        }
        if (seconds < 5 || seconds > 600) {
            throw new ValidationException("poll_interval_seconds must be between 5s and 10m");
        }
        return seconds;
    }

    /**
     * В CALLBACK-режиме ключ колбека обязателен (одноразовых токенов больше нет);
     * в polling — принудительно null. Ключ должен существовать и быть живым.
     */
    private UUID normalizeCallbackApiKey(ExternalGateCompletionMode mode, UUID callbackApiKeyId) {
        if (mode != ExternalGateCompletionMode.CALLBACK) {
            return null;
        }
        if (callbackApiKeyId == null) {
            throw new ValidationException("callback_api_key_id is required in callback mode");
        }
        return apiKeyRepository.findById(callbackApiKeyId)
                .filter(key -> key.getRevokedAt() == null)
                .orElseThrow(() -> new ValidationException(
                        "callback_api_key_id must reference an active API key: " + callbackApiKeyId))
                .getId();
    }

    private void validateCompletionModeAvailability(
            ExternalGateCompletionMode mode, int timeout, int pollInterval) {
        if (mode == ExternalGateCompletionMode.CALLBACK
                && (properties.getPublicBaseUrl() == null || properties.getPublicBaseUrl().isBlank())) {
            throw new ValidationException(
                    "CALLBACK completion requires a public-base-url reachable from the external system;"
                            + " use polling mode otherwise");
        }
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest(value.getBytes(StandardCharsets.UTF_8))) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
