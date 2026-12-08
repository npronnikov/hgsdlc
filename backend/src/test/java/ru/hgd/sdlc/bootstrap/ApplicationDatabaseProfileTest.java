package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApplicationDatabaseProfileTest {
    @Test
    void backendWithoutDatabaseConfigurationDoesNotFallBackToH2() {
        var environment = configuration("prod");

        assertThrows(IllegalArgumentException.class, () -> environment.getRequiredProperty("spring.datasource.url"));
        assertEquals("false", environment.getRequiredProperty("spring.h2.console.enabled"));
    }

    @Test
    void localPostgresProfileHasDevelopmentDefaultsAndDisablesTheConsole() {
        var environment = configuration("local", "postgres");

        assertEquals("jdbc:postgresql://localhost:5432/hgsdlc", environment.getRequiredProperty("spring.datasource.url"));
        assertEquals("seed", environment.getRequiredProperty("auth.initialization.mode"));
        assertEquals("false", environment.getRequiredProperty("spring.h2.console.enabled"));
    }

    @Test
    void e2eStillSelectsAnIsolatedH2Database() {
        var environment = configuration("e2e");

        assertTrue(environment.getRequiredProperty("spring.datasource.url").startsWith("jdbc:h2:mem:hgsdlc_e2e;"));
        assertEquals("false", environment.getRequiredProperty("spring.h2.console.enabled"));
    }

    private StandardEnvironment configuration(String... profiles) {
        var environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.setActiveProfiles(profiles);
        ConfigDataEnvironmentPostProcessor.applyTo(environment);
        return environment;
    }
}
