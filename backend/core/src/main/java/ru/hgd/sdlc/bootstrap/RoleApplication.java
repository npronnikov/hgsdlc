package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;

import java.util.Locale;
import java.util.Map;

final class RoleApplication {
    private static final String ROLE_PROPERTY = "hgsdlc.application.role";

    private RoleApplication() {
    }

    static void run(Class<?> source, ApplicationRole role, String[] args) {
        var arguments = new DefaultApplicationArguments(args);
        if (WorkerSchemaMigration.requested(arguments)) {
            WorkerSchemaMigration.run(arguments);
            return;
        }

        String expectedRole = role.name().toLowerCase(Locale.ROOT);
        var application = new SpringApplication(source);
        application.setDefaultProperties(Map.of(ROLE_PROPERTY, expectedRole));
        application.addInitializers(context -> {
            var environment = context.getEnvironment();
            if (ApplicationRole.read(environment) != role) {
                throw new IllegalArgumentException(source.getSimpleName() + " requires " + ROLE_PROPERTY + "=" + expectedRole);
            }
            // Role-specific conditions see the same canonical spelling as ApplicationRole.
            environment.getPropertySources().addFirst(
                    new MapPropertySource("hgsdlcPackagedApplicationRole", Map.of(ROLE_PROPERTY, expectedRole)));
        });
        application.run(args);
    }
}
