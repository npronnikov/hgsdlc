package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.adapters.persistence.externalgate.EncryptedDbSecretStore;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateSecretRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalGateSecretEntity;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EncryptedDbSecretStoreTest {

    private static byte[] masterKey() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        return key;
    }

    /** In-memory реализация порта: шифротекст не расшифровывается в тестах хранилища. */
    private static ExternalGateSecretRepository inMemoryRepo() {
        Map<UUID, ExternalGateSecretEntity> rows = new HashMap<>();
        return new ExternalGateSecretRepository() {
            @Override
            public ExternalGateSecretEntity save(ExternalGateSecretEntity entity) {
                rows.put(entity.getId(), entity);
                return entity;
            }

            @Override
            public Optional<ExternalGateSecretEntity> findById(UUID id) {
                return Optional.ofNullable(rows.get(id));
            }

            @Override
            public void deleteById(UUID id) {
                rows.remove(id);
            }
        };
    }

    @Test
    void storeAndResolveRoundTripKeepsPlaintextOutOfDatabase() {
        var repo = inMemoryRepo();
        var store = new EncryptedDbSecretStore(repo, masterKey());
        String ref = store.store("jenkins-api-token".getBytes(StandardCharsets.UTF_8));

        assertThat(ref).startsWith("encdb://");
        AtomicReference<String> persisted = new AtomicReference<>();
        repo.findById(UUID.fromString(ref.substring("encdb://".length())))
                .ifPresent(entity -> persisted.set(entity.getCiphertext()));
        assertThat(persisted.get()).doesNotContain("jenkins-api-token");
        assertThat(new String(store.resolve(ref), StandardCharsets.UTF_8)).isEqualTo("jenkins-api-token");
    }

    @Test
    void deleteRemovesSecret() {
        var store = new EncryptedDbSecretStore(inMemoryRepo(), masterKey());
        String ref = store.store("x".getBytes(StandardCharsets.UTF_8));
        store.delete(ref);
        assertThatThrownBy(() -> store.resolve(ref)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void deleteAcceptsLegacyInMemoryReferenceAfterUpgrade() {
        var store = new EncryptedDbSecretStore(inMemoryRepo(), masterKey());

        store.delete("mem://legacy");

        assertThatThrownBy(() -> store.resolve("mem://legacy"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tamperedCiphertextFailsClosed() {
        var repo = inMemoryRepo();
        var store = new EncryptedDbSecretStore(repo, masterKey());
        String ref = store.store("secret-value".getBytes(StandardCharsets.UTF_8));
        UUID id = UUID.fromString(ref.substring("encdb://".length()));
        repo.findById(id).ifPresent(entity -> {
            entity.setCiphertext(entity.getCiphertext().substring(0, entity.getCiphertext().length() - 4) + "AAAA");
        });
        assertThatThrownBy(() -> store.resolve(ref)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void wrongMasterKeyCannotDecrypt() {
        var repo = inMemoryRepo();
        var store = new EncryptedDbSecretStore(repo, masterKey());
        String ref = store.store("secret-value".getBytes(StandardCharsets.UTF_8));
        var otherStore = new EncryptedDbSecretStore(repo, masterKey());
        assertThatThrownBy(() -> otherStore.resolve(ref)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void masterKeyMustBe32Bytes() {
        assertThatThrownBy(() -> new EncryptedDbSecretStore(inMemoryRepo(), new byte[16]))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> EncryptedDbSecretStore.decodeMasterKey("not-base64!!!"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
