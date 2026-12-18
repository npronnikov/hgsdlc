package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.adapters.externalgate.jenkins.JenkinsExternalGateProvider;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class ExternalGateContextSmokeTest {

    @Autowired
    private ExternalGateProviderRegistry providerRegistry;

    @Autowired
    private SecretStorePort secretStore;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("jenkinsExternalGateProvider")
    private ExternalGateProviderPort jenkinsProvider;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("gitLabExternalGateProvider")
    private ExternalGateProviderPort gitLabProvider;

    @Test
    void contextBootsWithExternalGateBeansAndChangelog() {
        assertThat(providerRegistry.require("jenkins")).isSameAs(jenkinsProvider);
        assertThat(jenkinsProvider).isInstanceOf(JenkinsExternalGateProvider.class);
        // gitlab-провайдер зарегистрирован тем же реестром
        assertThat(providerRegistry.require("gitlab")).isSameAs(gitLabProvider);
        assertThat(providerRegistry.supports("gitlab")).isTrue();
        String ref = secretStore.store("token".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(ref).startsWith("encdb://");
        assertThat(new String(secretStore.resolve(ref), java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo("token");
    }
}
