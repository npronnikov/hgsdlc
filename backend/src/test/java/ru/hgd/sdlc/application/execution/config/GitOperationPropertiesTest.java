package ru.hgd.sdlc.application.execution.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitOperationPropertiesTest {

    @Test
    void defaultsToNineHundredSeconds() {
        GitOperationProperties properties = bind(Map.of());

        assertEquals(900, properties.getTimeoutSeconds());
    }

    @Test
    void bindsConfiguredValue() {
        GitOperationProperties properties = bind(Map.of("runtime.git.timeout-seconds", "1200"));

        assertEquals(1200, properties.getTimeoutSeconds());
    }

    @Test
    void rejectsNonPositiveTimeout() {
        BindException exception = assertThrows(BindException.class,
                () -> bind(Map.of("runtime.git.timeout-seconds", "0")));
        assertTrue(exception.getCause().getCause().getCause() instanceof IllegalArgumentException);
    }

    private static GitOperationProperties bind(Map<String, String> values) {
        GitOperationProperties properties = new GitOperationProperties();
        new Binder(new MapConfigurationPropertySource(values))
                .bind("runtime.git", Bindable.ofInstance(properties));
        return properties;
    }
}
