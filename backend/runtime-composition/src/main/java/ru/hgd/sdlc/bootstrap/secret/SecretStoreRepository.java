package ru.hgd.sdlc.bootstrap.secret;


import java.util.Optional;
import java.util.UUID;

public interface SecretStoreRepository {
    SecretStoreEntry save(SecretStoreEntry entity);

    Optional<SecretStoreEntry> findById(UUID id);

    void deleteById(UUID id);
}
