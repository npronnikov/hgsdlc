package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Управление конфигурациями адаптеров проекта: серверный технический ID, YAML как единственное
 * представление, секрет через SecretStore (в БД — только opaque ref), test connection
 * без запуска job. Callback-режим запрещён без публичного base URL и флага inbound.
 */
@Service
public class ExternalAdapterConfigService {
    private static final Logger log = LoggerFactory.getLogger(ExternalAdapterConfigService.class);

    private final ExternalAdapterConfigRepository configRepository;
    private final RunExternalGateBindingRepository bindingRepository;
    private final ExternalGateProviderRegistry providerRegistry;
    private final ExternalHttpTransportPort transport;
    private final SecretStorePort secretStore;
    private final ExternalGateCallbackTokenService callbackTokenService;
    private final ExternalGateProperties properties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserActivityRecorder activityRecorder;

    public ExternalAdapterConfigService(
            ExternalAdapterConfigRepository configRepository,
            RunExternalGateBindingRepository bindingRepository,
            ExternalGateProviderRegistry providerRegistry,
            ExternalHttpTransportPort transport,
            SecretStorePort secretStore,
            ExternalGateCallbackTokenService callbackTokenService,
            ExternalGateProperties properties) {
        this.configRepository = configRepository;
        this.bindingRepository = bindingRepository;
        this.providerRegistry = providerRegistry;
        this.transport = transport;
        this.secretStore = secretStore;
        this.callbackTokenService = callbackTokenService;
        this.properties = properties;
    }

    public record CreateCommand(
            UUID projectId,
            String providerType,
            String displayName,
            String configYaml,
            String secretValue,
            boolean activate,
            ExternalGateCompletionMode completionMode,
            Integer completionTimeoutSeconds,
            Integer pollIntervalSeconds
    ) {
    }

    public record UpdateCommand(
            String displayName,
            String configYaml,
            String secretValue,
            ExternalAdapterStatus status,
            ExternalGateCompletionMode completionMode,
            Integer completionTimeoutSeconds,
            Integer pollIntervalSeconds
    ) {
    }

    public record TestConnectionResult(boolean ok, String code, String message, String jobInfo) {
    }

    public record MutationResult(ExternalAdapterConfigEntity adapter, String callbackTokenOnce) { }

    public List<ExternalAdapterConfigEntity> listByProject(java.util.UUID projectId) {
        return configRepository.findByProjectId(projectId);
    }

    public ExternalAdapterConfigEntity get(String id) {
        return configRepository.findById(id)
                .filter(adapter -> adapter.getDeletedAt() == null)
                .orElseThrow(() -> new NotFoundException("Adapter not found: " + id));
    }

    public ExternalAdapterConfigEntity create(CreateCommand command) {
        return createWithToken(command).adapter();
    }

    public MutationResult createWithToken(CreateCommand command) {
        String providerType = command.providerType() == null ? "" : command.providerType().trim().toLowerCase(Locale.ROOT);
        String id = providerType + "@" + UUID.randomUUID().toString().replace("-", "");
        if (command.projectId() == null) {
            throw new ValidationException("project_id is required");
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
        ExternalGateCompletionMode completionMode = command.completionMode();
        if (completionMode == null) {
            throw new ValidationException("completion_mode is required");
        }
        ExternalGateRequestParameters.validateCompletion(config, completionMode);
        int timeout = normalizeTimeout(command.completionTimeoutSeconds());
        int pollInterval = normalizePollInterval(command.pollIntervalSeconds());
        validateCompletionModeAvailability(completionMode, timeout, pollInterval);
        ExternalGateCallbackTokenService.IssuedToken token = completionMode == ExternalGateCompletionMode.CALLBACK
                ? callbackTokenService.issue() : null;

        Instant now = Instant.now();
        String secretRef = secretStore.store(command.secretValue().getBytes(StandardCharsets.UTF_8));
        ExternalAdapterConfigEntity entity = ExternalAdapterConfigEntity.builder()
                .id(id)
                .projectId(command.projectId())
                .providerType(providerType)
                .displayName(command.displayName().trim())
                .activeDisplayName(command.displayName().trim())
                .configYaml(command.configYaml())
                .configSha256(sha256(command.configYaml()))
                .secretRef(secretRef)
                .completionMode(completionMode)
                .completionTimeoutSeconds(timeout)
                .pollIntervalSeconds(pollInterval)
                .callbackTokenHash(token == null ? null : token.hash())
                .callbackTokenIssuedAt(token == null ? null : now)
                .status(command.activate() ? ExternalAdapterStatus.ACTIVE : ExternalAdapterStatus.UNVERIFIED)
                .createdAt(now)
                .updatedAt(now)
                .build();
        try {
            ExternalAdapterConfigEntity saved = configRepository.save(entity);
            recordCallbackTokenIssued(saved, token == null ? null : token.plaintext(), "created");
            if (token == null) {
                recordMutation(saved, "create", true);
            }
            return new MutationResult(saved, token == null ? null : token.plaintext());
        } catch (RuntimeException ex) {
            // адаптер не создан — секрет не должен переживать неудачную вставку
            deleteSecretQuietly(secretRef);
            // уникальны и id, и (project, provider_type, display_name) — называем оба,
            // иначе конфликт display name маскируется под «id уже занят»
            throw ex instanceof DataIntegrityViolationException
                    ? new ValidationException("Adapter already exists (project display name): "
                    + id + " / " + entity.getDisplayName())
                    : ex;
        }
    }

    @Transactional
    public ExternalAdapterConfigEntity update(String id, UpdateCommand command) {
        return updateWithToken(id, command).adapter();
    }

    @Transactional
    public MutationResult updateWithToken(String id, UpdateCommand command) {
        ExternalAdapterConfigEntity entity = lockAvailable(id);
        if (command.status() != null && command.status() != ExternalAdapterStatus.ACTIVE) {
            throw new ValidationException("Use DELETE to remove an adapter");
        }
        ExternalGateProviderPort.ProviderConfig config = providerRegistry.require(entity.getProviderType())
                .parseAndValidate(command.configYaml() == null ? entity.getConfigYaml() : command.configYaml());
        ExternalGateCompletionMode effectiveMode = command.completionMode() != null
                ? command.completionMode() : entity.getCompletionMode();
        if (effectiveMode != entity.getCompletionMode()
                && bindingRepository.existsByAdapterIdAndRunStatusIn(id, RunStatus.activeStatuses())) {
            throw new ConflictException("Completion mode cannot change while adapter is bound to an active Run: " + id);
        }
        ExternalGateRequestParameters.validateCompletion(config, effectiveMode);
        if (command.configYaml() != null) {
            entity.setConfigYaml(command.configYaml());
            entity.setConfigSha256(sha256(command.configYaml()));
        }
        if (command.displayName() != null && !command.displayName().isBlank()) {
            entity.setDisplayName(command.displayName().trim());
            entity.setActiveDisplayName(command.displayName().trim());
        }
        int effectiveTimeout = normalizeTimeout(command.completionTimeoutSeconds() != null
                ? command.completionTimeoutSeconds() : entity.getCompletionTimeoutSeconds());
        int effectivePollInterval = normalizePollInterval(command.pollIntervalSeconds() != null
                ? command.pollIntervalSeconds() : entity.getPollIntervalSeconds());
        validateCompletionModeAvailability(effectiveMode, effectiveTimeout, effectivePollInterval);
        ExternalGateCallbackTokenService.IssuedToken token =
                effectiveMode == ExternalGateCompletionMode.CALLBACK
                        && entity.getCompletionMode() != ExternalGateCompletionMode.CALLBACK
                        ? callbackTokenService.issue() : null;
        entity.setCompletionMode(effectiveMode);
        entity.setCompletionTimeoutSeconds(effectiveTimeout);
        entity.setPollIntervalSeconds(effectivePollInterval);
        if (effectiveMode == ExternalGateCompletionMode.POLLING) {
            entity.setCallbackTokenHash(null);
            entity.setCallbackTokenIssuedAt(null);
        } else if (token != null) {
            entity.setCallbackTokenHash(token.hash());
            entity.setCallbackTokenIssuedAt(Instant.now());
        }
        if (command.status() != null) {
            entity.setStatus(command.status());
        }
        entity.setUpdatedAt(Instant.now());
        // Validation above must precede secret storage. Keep the old ref until save succeeds.
        String replacedSecretRef = null;
        if (command.secretValue() != null && !command.secretValue().isBlank()) {
            replacedSecretRef = entity.getSecretRef();
            entity.setSecretRef(secretStore.store(command.secretValue().getBytes(StandardCharsets.UTF_8)));
        }
        ExternalAdapterConfigEntity saved;
        try {
            saved = configRepository.save(entity);
        } catch (RuntimeException ex) {
            if (replacedSecretRef != null) {
                deleteSecretQuietly(entity.getSecretRef());
                entity.setSecretRef(replacedSecretRef);
            }
            if (ex instanceof DataIntegrityViolationException) {
                throw new ValidationException("Adapter display name already used: " + command.displayName());
            }
            throw ex;
        }
        if (replacedSecretRef != null) {
            String oldReference = replacedSecretRef;
            String newReference = entity.getSecretRef();
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        if (status == STATUS_COMMITTED) deleteSecretQuietly(oldReference);
                        else if (status == STATUS_ROLLED_BACK) deleteSecretQuietly(newReference);
                    }
                });
            } else {
                deleteSecretQuietly(oldReference);
            }
        }
        recordCallbackTokenIssued(saved, token == null ? null : token.plaintext(), "reissued");
        if (token == null) {
            recordMutation(saved, "update", replacedSecretRef != null);
        }
        return new MutationResult(saved, token == null ? null : token.plaintext());
    }

    @Transactional
    public MutationResult rotateCallbackToken(String id) {
        ExternalAdapterConfigEntity entity = lockAvailable(id);
        if (entity.getCompletionMode() != ExternalGateCompletionMode.CALLBACK) {
            throw new ValidationException("Callback token requires CALLBACK completion mode");
        }
        var token = callbackTokenService.issue();
        entity.setCallbackTokenHash(token.hash());
        entity.setCallbackTokenIssuedAt(Instant.now());
        entity.setUpdatedAt(Instant.now());
        ExternalAdapterConfigEntity saved = configRepository.save(entity);
        recordCallbackTokenIssued(saved, token.plaintext(), "rotated");
        return new MutationResult(saved, token.plaintext());
    }

    /**
     * Callback-токен человек видит один раз — в ответе этого запроса. Событие журнала пишется
     * вместе с токеном в одной транзакции: доказательное событие не расходится с фактом выдачи.
     * Сам токен в журнал не попадает.
     */
    private void recordCallbackTokenIssued(ExternalAdapterConfigEntity adapter, String tokenOnce, String verb) {
        if (tokenOnce == null || activityRecorder == null) { return; }
        activityRecorder.record(UserActivityRecord.builder()
                .type(UserActivityType.SECRET_VIEW)
                .action("external_gate.callback_token." + verb)
                .entityType("external_gate_adapter")
                .entityId(adapter.getId())
                .entityTitle(adapter.getDisplayName())
                .projectId(adapter.getProjectId())
                .build());
    }

    /**
     * Создание и изменение адаптера без выдачи callback-токена: маршрут в таблице журнала
     * пропущен, поэтому событие изменения пишет служба — вместе с адаптером. Секрет и адрес
     * конфигурации не переносятся. Выдача токена записана отдельным событием {@link #recordCallbackTokenIssued}.
     */
    private void recordMutation(ExternalAdapterConfigEntity adapter, String verb, boolean secretChanged) {
        if (activityRecorder == null) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("provider_type", adapter.getProviderType());
        details.put("completion_mode", String.valueOf(adapter.getCompletionMode()));
        details.put("status", String.valueOf(adapter.getStatus()));
        details.put("key_replaced", secretChanged);
        activityRecorder.record(UserActivityRecord.builder()
                .type(UserActivityType.USER_MUTATION)
                .action("projects.external_gates.adapters." + verb)
                .entityType("external_gate_adapter")
                .entityId(adapter.getId())
                .entityTitle(adapter.getDisplayName())
                .projectId(adapter.getProjectId())
                .details(details)
                .build());
    }

    private ExternalAdapterConfigEntity lockAvailable(String id) {
        return configRepository.lockById(id).filter(adapter -> adapter.getDeletedAt() == null)
                .orElseThrow(() -> new NotFoundException("Adapter not found: " + id));
    }

    @Transactional
    public void delete(UUID projectId, String id) {
        ExternalAdapterConfigEntity entity = configRepository.lockById(id)
                .orElseThrow(() -> new NotFoundException("Adapter not found: " + id));
        if (!entity.getProjectId().equals(projectId)) {
            throw new NotFoundException("Adapter not found: " + id);
        }
        if (entity.getDeletedAt() == null) {
            if (bindingRepository.existsByAdapterIdAndRunStatusIn(id, RunStatus.activeStatuses())) {
                throw new ConflictException("Adapter is bound to an active Run: " + id);
            }
            entity.setDeletedAt(Instant.now());
            entity.setActiveDisplayName(null);
            entity.setStatus(ExternalAdapterStatus.DISABLED);
            entity.setCallbackTokenHash(null);
            entity.setCallbackTokenIssuedAt(null);
            entity.setUpdatedAt(Instant.now());
            configRepository.save(entity);
        }
        if (entity.getSecretDeletedAt() != null) return;
        Runnable eraseSecret = () -> eraseSecret(entity);
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() { eraseSecret.run(); }
            });
        } else {
            eraseSecret.run();
        }
    }

    /** Retried by the scheduler after crashes or temporary SecretStore failures. */
    public void retryPendingSecretCleanup() {
        for (ExternalAdapterConfigEntity adapter : configRepository.findPendingSecretCleanup()) {
            eraseSecret(adapter);
        }
    }

    private void eraseSecret(ExternalAdapterConfigEntity adapter) {
        try {
            secretStore.delete(adapter.getSecretRef());
            configRepository.markSecretDeletedAndFinalize(adapter.getId());
        } catch (RuntimeException ex) {
            log.warn("Adapter secret deletion can be retried adapter_id={}", adapter.getId(), ex);
        }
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

    private void validateCompletionModeAvailability(
            ExternalGateCompletionMode mode, int timeout, int pollInterval) {
        if (mode == ExternalGateCompletionMode.CALLBACK
                && (properties.getPublicBaseUrl() == null || properties.getPublicBaseUrl().isBlank())) {
            throw new ValidationException(
                    "To use CALLBACK completion, set the HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL environment variable"
                            + " to a base URL reachable from the external system. Otherwise, use polling mode.");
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
