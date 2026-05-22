package ru.hgd.sdlc.application.auth;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthPropertiesTest {
    @Test
    void defaultsToBootstrapWithoutSeedUsers() {
        AuthProperties properties = new AuthProperties();

        assertEquals(AuthInitializationMode.BOOTSTRAP, properties.getInitialization().getMode());
        assertTrue(properties.getSeedUsers().isEmpty());
    }

    @Test
    void rejectsUnknownInitializationMode() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertyConfig.class)
                .withPropertyValues("auth.initialization.mode=unknown")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(AuthProperties.class)
    static class PropertyConfig {
    }
}
