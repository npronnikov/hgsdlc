package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
    void e2eUsesTheDedicatedFileDatabase() {
        var environment = configuration("e2e");
        environment.getPropertySources().addFirst(new MapPropertySource("stand", Map.of(
                "DB_URL", "jdbc:postgresql://another-environment:5432/hgsdlc",
                "DB_USERNAME", "unrelated",
                "DB_PASSWORD", "unrelated",
                "HGSDLC_E2E_DB_PATH", "/tmp/e2e-stand/database")));

        assertEquals("jdbc:h2:file:/tmp/e2e-stand/database;MODE=PostgreSQL",
                environment.getRequiredProperty("spring.datasource.url"));
        assertEquals("sa", environment.getRequiredProperty("spring.datasource.username"));
        assertEquals("", environment.getRequiredProperty("spring.datasource.password"));
        assertEquals("true", environment.getRequiredProperty("spring.liquibase.enabled"));
        assertEquals("false", environment.getRequiredProperty("spring.h2.console.enabled"));
    }

    @Test
    void e2eRequiresTheDedicatedDatabasePath() {
        var environment = configuration("e2e");

        assertThrows(IllegalArgumentException.class, () -> environment.getRequiredProperty("spring.datasource.url"));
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
