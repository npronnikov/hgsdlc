package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class ApiKeyService implements ApiKeyCommandUseCase, ApiKeyQueryUseCase {
    private static final Logger log = LoggerFactory.getLogger(ApiKeyService.class);
    private static final String TOKEN_PREFIX = "hgd_";
    private static final int PREFIX_HEX_LENGTH = 8;

    private final ApiKeyRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom secureRandom = new SecureRandom();

    public ApiKeyService(ApiKeyRepository repository, PasswordEncoder passwordEncoder) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public CreateApiKeyResult createApiKey(String name, Instant expiresAt, Set<String> allowedProjectIds, String createdBy) {
        if (name == null || name.isBlank()) {
            throw new ValidationException("API key name is required");
        }
        if (allowedProjectIds == null || allowedProjectIds.isEmpty()) {
            throw new ValidationException("At least one allowed project must be specified");
        }
        if (expiresAt == null || !expiresAt.isAfter(Instant.now())) {
            throw new ValidationException("expires_at must be a future timestamp");
        }
        // V07/V12: name 255 и валидность UUID проверяются до генерации секрета и записи.
        ViolationCollector storage = new ViolationCollector();
        CatalogStorageRules.text(storage, "/name", "name", name, 255);
        validateAllowedProjectIds(storage, allowedProjectIds);
        storage.throwIfAny();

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
        log.info("API key created: id={} name={} createdBy={}", entity.getId(), name, createdBy);
        return new CreateApiKeyResult(entity, plaintext);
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
        // V12: null внутри множества — 400 вместо NPE из UUID.fromString.
        ViolationCollector storage = new ViolationCollector();
        validateAllowedProjectIds(storage, allowedProjectIds);
        storage.throwIfAny();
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

    private void validateAllowedProjectIds(ViolationCollector collector, Set<String> allowedProjectIds) {
        for (String projectId : allowedProjectIds) {
            if (projectId == null) {
                collector.add(ValidationViolation.body(ViolationCodes.REQUIRED, "/allowed_project_ids",
                        "allowed_project_ids must not contain null"));
                continue;
            }
            try {
                UUID.fromString(projectId);
            } catch (IllegalArgumentException | NullPointerException ex) {
                collector.add(ValidationViolation.body(ViolationCodes.INVALID_FORMAT, "/allowed_project_ids",
                        "allowed_project_ids must contain UUIDs"));
            }
        }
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
