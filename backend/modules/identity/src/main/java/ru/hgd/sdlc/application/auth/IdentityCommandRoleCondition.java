package ru.hgd.sdlc.application.auth;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Keeps command services out of the production Worker while allowing legacy test/rollback composition. */
public final class IdentityCommandRoleCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return commandsAvailable(context.getEnvironment());
    }

    public static boolean commandsAvailable(Environment environment) {
        boolean worker = "worker".equalsIgnoreCase(environment.getProperty("hgsdlc.application.role", "standalone").trim());
        boolean legacy = environment.getProperty("hgsdlc.scheduler.legacy-timers", Boolean.class,
                !environment.getProperty("hgsdlc.scheduler.enabled", Boolean.class, false));
        return !worker || legacy;
    }
}
