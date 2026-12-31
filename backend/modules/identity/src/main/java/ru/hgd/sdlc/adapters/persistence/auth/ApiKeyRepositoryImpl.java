package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Transactional
public class ApiKeyRepositoryImpl implements ApiKeyRepository {
    private final ApiKeyJpaRepository jpa;

    public ApiKeyRepositoryImpl(ApiKeyJpaRepository jpa) {
        this.jpa = jpa;
    }

    @Override
    public ApiKeyEntity save(ApiKeyEntity entity) {
        return jpa.save(ApiKeyPersistenceEntity.fromDomain(entity)).toDomain();
    }

    @Override
    public Optional<ApiKeyEntity> findForUpdate(UUID id) {
        return jpa.findForUpdate(id).map(ApiKeyPersistenceEntity::toDomain);
    }

    @Override
    public Optional<ApiKeyEntity> findById(UUID id) {
        return jpa.findById(id).map(ApiKeyPersistenceEntity::toDomain);
    }

    @Override
    public Optional<ApiKeyEntity> findByKeyPrefix(String keyPrefix) {
        return jpa.findByKeyPrefix(keyPrefix).map(ApiKeyPersistenceEntity::toDomain);
    }

    @Override
    public List<ApiKeyEntity> findAll() {
        return jpa.findAllByOrderByCreatedAtDesc().stream().map(ApiKeyPersistenceEntity::toDomain).toList();
    }

    @Override
    public void touchLastUsed(UUID id, Instant now) {
        jpa.touchLastUsed(id, now);
    }
}
