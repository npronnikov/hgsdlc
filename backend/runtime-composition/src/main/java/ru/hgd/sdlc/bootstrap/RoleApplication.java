package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Locale;
import java.util.Map;

final class RoleApplication {
    private static final String ROLE_PROPERTY = "hgsdlc.application.role";

    private RoleApplication() {
    }

    static void run(Class<?> source, ApplicationRole role, String[] args) {
        var application = new SpringApplication(source);
        application.setDefaultProperties(defaultProperties(role));
        application.addInitializers(roleInitializer(source, role));
        application.run(args);
    }

    static SpringApplicationBuilder builder(Class<?> source, ApplicationRole role) {
        return new SpringApplicationBuilder(source)
                .properties(defaultProperties(role))
                .initializers(roleInitializer(source, role));
    }

    private static Map<String, Object> defaultProperties(ApplicationRole role) {
        // A routed command must read committed worker changes after the outbound HTTP request.
        return Map.of(ROLE_PROPERTY, role.name().toLowerCase(Locale.ROOT), "spring.jpa.open-in-view", "false",
                "hgsdlc.scheduler.enabled", "true");
    }

    private static ApplicationContextInitializer<ConfigurableApplicationContext> roleInitializer(
            Class<?> source, ApplicationRole role) {
        String expectedRole = role.name().toLowerCase(Locale.ROOT);
        return context -> {
            var environment = context.getEnvironment();
            if (ApplicationRole.read(environment) != role) {
                throw new IllegalArgumentException(source.getSimpleName() + " requires " + ROLE_PROPERTY + "=" + expectedRole);
            }
            // Role-specific conditions see the same canonical spelling as ApplicationRole.
            environment.getPropertySources().addFirst(
                    new MapPropertySource("hgsdlcPackagedApplicationRole", Map.of(ROLE_PROPERTY, expectedRole)));
        };
    }
}
