package ru.hgd.sdlc.bootstrap.secret;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface SecretStoreJpaRepository extends JpaRepository<SecretStoreEntry, UUID> {
}
