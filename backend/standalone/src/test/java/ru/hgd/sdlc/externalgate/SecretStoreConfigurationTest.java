package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.bootstrap.secret.EncryptedDbSecretStore;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreConfiguration;
import ru.hgd.sdlc.bootstrap.secret.SecretStoreRepository;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SecretStoreConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(SecretStoreConfiguration.class)
            .withBean(SecretStoreRepository.class, () -> mock(SecretStoreRepository.class));

    @Test
    void missingEncryptionKeyPreventsStartup() {
        contextRunner.run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage(
                    "HGSDLC_SECRET_STORE_ENCRYPTION_KEY is required (Base64-encoded 32-byte key)");
        });
    }

    @Test
    void blankEncryptionKeyPreventsStartup() {
        contextRunner.withPropertyValues("runtime.external-gate.secret-store-encryption-key= ")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void configuredEncryptionKeySelectsEncryptedDatabaseStore() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        contextRunner.withPropertyValues("runtime.external-gate.secret-store-encryption-key=" + key)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(SecretStorePort.class)).isInstanceOf(EncryptedDbSecretStore.class);
                });
    }

    @Test
    void configuredAlternativePortReplacesDefaultDatabaseStore() {
        SecretStorePort alternative = mock(SecretStorePort.class);
        contextRunner.withBean(SecretStorePort.class, () -> alternative)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(SecretStorePort.class);
                    assertThat(context.getBean(SecretStorePort.class)).isSameAs(alternative);
                });
    }

    @Test
    void invalidEncryptionKeyPreventsStartup() {
        contextRunner.withPropertyValues("runtime.external-gate.secret-store-encryption-key=invalid")
                .run(context -> assertThat(context).hasFailed());
    }
}
