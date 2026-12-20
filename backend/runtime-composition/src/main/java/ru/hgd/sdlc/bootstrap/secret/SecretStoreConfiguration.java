package ru.hgd.sdlc.bootstrap.secret;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;

/**
 * Секреты интеграций всегда сохраняются в БД с шифрованием AES-GCM.
 * Ключ обязателен при запуске приложения.
 */
@Configuration
public class SecretStoreConfiguration {
    static final String MASTER_KEY_ENV = "HGSDLC_SECRET_STORE_ENCRYPTION_KEY";

    @Bean
    @ConditionalOnMissingBean(SecretStorePort.class)
    public SecretStorePort secretStore(
            SecretStoreRepository repository,
            @Value("${runtime.external-gate.secret-store-encryption-key:}") String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException(MASTER_KEY_ENV
                    + " is required (Base64-encoded 32-byte key)");
        }
        return new EncryptedDbSecretStore(repository, EncryptedDbSecretStore.decodeMasterKey(base64Key));
    }
}
