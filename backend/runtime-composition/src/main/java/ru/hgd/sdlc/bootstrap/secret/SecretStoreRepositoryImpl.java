package ru.hgd.sdlc.bootstrap.secret;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class SecretStoreRepositoryImpl implements SecretStoreRepository {
    private final SecretStoreJpaRepository repository;

    public SecretStoreRepositoryImpl(SecretStoreJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public SecretStoreEntry save(SecretStoreEntry entity) {
        return repository.save(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SecretStoreEntry> findById(UUID id) {
        return repository.findById(id);
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }
}
