package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateSecretRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;

/**
 * Выбор физического хранилища секретов: при заданном HGSDLC_EXTERNAL_GATE_SECRET_ENCRYPTION_KEY —
 * AES-GCM в БД, иначе in-memory с предупреждением (dev/тесты).
 */
@Configuration
public class ExternalGateSecretStoreConfig {
    private static final Logger log = LoggerFactory.getLogger(ExternalGateSecretStoreConfig.class);
    static final String MASTER_KEY_ENV = "HGSDLC_EXTERNAL_GATE_SECRET_ENCRYPTION_KEY";

    @Bean
    public SecretStorePort externalGateSecretStore(ExternalGateSecretRepository repository) {
        String base64Key = System.getenv(MASTER_KEY_ENV);
        if (base64Key == null || base64Key.isBlank()) {
            log.warn("external_gate_secret_store_in_memory: {} is not set; adapter tokens"
                    + " will not survive restart. Configure the key for server deployments.", MASTER_KEY_ENV);
            return new InMemorySecretStore();
        }
        return new EncryptedDbSecretStore(repository, EncryptedDbSecretStore.decodeMasterKey(base64Key));
    }
}
