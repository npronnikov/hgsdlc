package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service("apiKeyService")
public class ApiKeyService implements ApiKeyCommandUseCase, ApiKeyQueryUseCase {
    private static final Logger log = LoggerFactory.getLogger(ApiKeyService.class);
    private static final String TOKEN_PREFIX = "hgd_";
    private static final int PREFIX_HEX_LENGTH = 8;
    /** Ширина колонки name: более длинное имя база отвергает при записи. */
    private static final int MAX_NAME_LENGTH = 255;

    private final ApiKeyRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final UserActivityRecorder activityRecorder;
    private final ActivityDetailsSanitizer sanitizer;
    private final SecureRandom secureRandom = new SecureRandom();
    /** Контекст запроса журнала действий: отклонённую попытку записывает сама служба, и перехватчик её не повторяет. */
    @Autowired(required = false)
    private ActivityRequestContextPort requestContext;

    public ApiKeyService(ApiKeyRepository repository, PasswordEncoder passwordEncoder,
                         UserActivityRecorder activityRecorder, ActivityDetailsSanitizer sanitizer) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
        this.activityRecorder = activityRecorder;
        this.sanitizer = sanitizer;
    }

    @Override
    @Transactional
    public CreateApiKeyResult createApiKey(String name, Instant expiresAt, Set<String> allowedProjectIds, String createdBy) {
        if (name == null || name.isBlank()) {
            throw rejected(name, createdBy, "API key name is required");
        }
        if (name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) {
            throw rejected(name, createdBy, "API key name must be at most " + MAX_NAME_LENGTH + " characters");
        }
        if (allowedProjectIds == null || allowedProjectIds.isEmpty()) {
            throw rejected(name, createdBy, "At least one allowed project must be specified");
        }
        if (expiresAt == null || !expiresAt.isAfter(Instant.now())) {
            throw rejected(name, createdBy, "expires_at must be a future timestamp");
        }

        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);
        String hexSecret = HexFormat.of().formatHex(randomBytes);
        String keyPrefix = hexSecret.substring(0, PREFIX_HEX_LENGTH);
        String plaintext = TOKEN_PREFIX + hexSecret;
        String keyHash = passwordEncoder.encode(plaintext);

        ApiKeyEntity entity = new ApiKeyEntity(
                UUID.randomUUID(),
                name,
                keyPrefix,
                keyHash,
                expiresAt,
                Instant.now(),
                createdBy,
                allowedProjectIds
        );
        repository.save(entity);
        // имя ключа вводит пользователь и в нём бывает секрет: журнал приложения маскирует его так же, как журнал действий
        log.info("API key created: id={} name={} createdBy={}", entity.getId(), sanitizer.sanitizeValue(name), createdBy);
        // Ключ показывается один раз — это раскрытие секрета, и оно всегда под аудитом
        activityRecorder.record(UserActivityRecord.builder()
                .type(UserActivityType.SECRET_VIEW)
                .action("api_key.created")
                .userId(createdBy)
                .entityType("api_key")
                .entityId(entity.getId().toString())
                .entityTitle(name)
                .details(Map.of("allowed_projects", allowedProjectIds.size(), "expires_at", String.valueOf(expiresAt)))
                .build());
        return new CreateApiKeyResult(entity, plaintext);
    }

    /** Попытка завести ключ, отклонённая проверкой, — тоже событие о секрете: пишется независимо от отката. */
    private ValidationException rejected(String name, String createdBy, String reason) {
        Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("name", name);
        details.put("reason", reason);
        if (requestContext != null) {
            requestContext.markFailureRecorded();
        }
        activityRecorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.SECRET_VIEW)
                .action("api_key.create_failed")
                .userId(createdBy)
                .entityType("api_key")
                .entityTitle(name)
                .result(ActivityResult.DENIED)
                .errorCode("validation_error")
                .errorMessage(reason)
                .details(details)
                .build());
        return new ValidationException(reason);
    }

    @Override
    @Transactional
    public ApiKeyEntity revokeApiKey(UUID id) {
        ApiKeyEntity entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("API key not found: " + id));
        entity.revoke(Instant.now());
        repository.save(entity);
        log.info("API key revoked: id={}", id);
        return entity;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApiKeyEntity> listApiKeys() {
        return repository.findAll();
    }

    @Override
    @Transactional
    public ApiKeyEntity updateApiKeyProjects(UUID id, Set<String> allowedProjectIds) {
        if (allowedProjectIds == null || allowedProjectIds.isEmpty()) {
            throw new ValidationException("At least one allowed project must be specified");
        }
        for (String projectId : allowedProjectIds) {
            try {
                UUID.fromString(projectId);
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("allowed_project_ids must contain UUIDs: " + projectId);
            }
        }
        ApiKeyEntity entity = repository.findById(id)
                .orElseThrow(() -> new NotFoundException("API key not found: " + id));
        if (!entity.isActive(Instant.now())) {
            throw new ValidationException("API key is revoked or expired: " + id);
        }
        entity.updateAllowedProjectIds(new java.util.LinkedHashSet<>(allowedProjectIds));
        ApiKeyEntity saved = repository.save(entity);
        log.info("API key projects updated: id={} projects={} ", entity.getId(), allowedProjectIds.size());
        return saved;
    }

    // No TX here by design: BCrypt verification takes tens of milliseconds and used to hold
    // a rw-transaction (pool connection) for every ApiKey-authenticated request. The read
    // gets a short repo TX; last_used_at is telemetry and is touched by a bulk update.
    @Override
    public Optional<ApiKeyEntity> authenticateApiKey(String rawToken) {
        if (rawToken == null || !rawToken.startsWith(TOKEN_PREFIX)) {
            return Optional.empty();
        }
        String hexPart = rawToken.substring(TOKEN_PREFIX.length());
        if (hexPart.length() < PREFIX_HEX_LENGTH) {
            return Optional.empty();
        }
        String prefix = hexPart.substring(0, PREFIX_HEX_LENGTH);
        Optional<ApiKeyEntity> found = repository.findByKeyPrefix(prefix);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        ApiKeyEntity entity = found.get();
        if (!entity.isActive(Instant.now())) {
            return Optional.empty();
        }
        if (!passwordEncoder.matches(rawToken, entity.getKeyHash())) {
            return Optional.empty();
        }
        repository.touchLastUsed(entity.getId(), Instant.now());
        return Optional.of(entity);
    }
}
