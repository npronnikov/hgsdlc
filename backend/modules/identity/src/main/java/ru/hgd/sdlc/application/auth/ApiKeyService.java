package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Conditional(IdentityCommandRoleCondition.class)
@Service("apiKeyService")
public class ApiKeyService implements ApiKeyCommandUseCase, ApiKeyQueryUseCase {
    private static final Logger log = LoggerFactory.getLogger(ApiKeyService.class);

    private final ApiKeyRepository repository;
    private final PasswordEncoder passwordEncoder;
    private final UserIdentityQueries users;
    private final SecureRandom secureRandom = new SecureRandom();

    public ApiKeyService(ApiKeyRepository repository, PasswordEncoder passwordEncoder,
                         UserIdentityQueries users) {
        this.users = users;
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    @Transactional
    public CreateApiKeyResult createApiKey(String name, Instant expiresAt, Set<String> allowedProjectIds,
                                           String createdBy, ApiKeyActor actor) {
        if (name == null || name.isBlank()) {
            throw new ValidationException("API key name is required");
        }
        if (allowedProjectIds == null || allowedProjectIds.isEmpty()) {
            throw new ValidationException("At least one allowed project must be specified");
        }
        if (expiresAt == null || !expiresAt.isAfter(Instant.now())) {
            throw new ValidationException("expires_at must be a future timestamp");
        }

        if (actor == null || (actor.keyType() == ApiKeyActor.Type.USER
                && users.findById(actor.actorUserId()).filter(User::isEnabled).isEmpty())) {
            throw new ValidationException("An active key actor is required");
        }
        byte[] randomBytes = new byte[32];
        secureRandom.nextBytes(randomBytes);
        String hexSecret = HexFormat.of().formatHex(randomBytes);
        String keyPrefix = hexSecret.substring(0, IdentityAuthentication.PREFIX_HEX_LENGTH);
        String plaintext = IdentityAuthentication.TOKEN_PREFIX + hexSecret;
        String keyHash = passwordEncoder.encode(plaintext);

        ApiKeyEntity entity = new ApiKeyEntity(
                UUID.randomUUID(),
                name,
                keyPrefix,
                keyHash,
                expiresAt,
                Instant.now(),
                createdBy,
                allowedProjectIds, actor
        );
        repository.save(entity);
        // имя ключа вводит пользователь, в нём бывает секрет: в журнал приложения оно не пишется
        log.info("API key created: id={} createdBy={}", entity.getId(), createdBy);
        return new CreateApiKeyResult(entity, plaintext);
    }

    @Override
    @Transactional
    public ApiKeyEntity revokeApiKey(UUID id) {
        ApiKeyEntity entity = repository.findForUpdate(id)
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
        ApiKeyEntity entity = repository.findForUpdate(id)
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
        return IdentityAuthentication.accepted(checkApiKey(rawToken));
    }

    @Override
    public ApiKeyAuthentication checkApiKey(String rawToken) {
        ApiKeyAuthentication result = IdentityAuthentication.checkApiKey(repository, passwordEncoder, users, rawToken);
        if (result.authenticated()) {
            repository.touchLastUsed(result.key().getId(), Instant.now());
        }
        return result;
    }
}
