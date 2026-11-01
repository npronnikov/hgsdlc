package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateSecretRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;

/**
 * Секреты адаптеров всегда сохраняются в БД с шифрованием AES-GCM.
 * Ключ обязателен при запуске приложения.
 */
@Configuration
public class ExternalGateSecretStoreConfig {
    static final String MASTER_KEY_ENV = "HGSDLC_SECRET_STORE_ENCRYPTION_KEY";

    @Bean
    public SecretStorePort externalGateSecretStore(
            ExternalGateSecretRepository repository,
            @Value("${runtime.external-gate.secret-store-encryption-key:}") String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException(MASTER_KEY_ENV
                    + " is required (Base64-encoded 32-byte key)");
        }
        return new EncryptedDbSecretStore(repository, EncryptedDbSecretStore.decodeMasterKey(base64Key));
    }
}
