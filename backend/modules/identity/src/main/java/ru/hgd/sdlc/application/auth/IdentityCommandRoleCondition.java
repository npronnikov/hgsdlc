package ru.hgd.sdlc.application.auth;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Command services belong to the API and Standalone roles. */
public final class IdentityCommandRoleCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return commandsAvailable(context.getEnvironment());
    }

    public static boolean commandsAvailable(Environment environment) {
        return !"worker".equalsIgnoreCase(environment.getProperty("hgsdlc.application.role", "standalone").trim());
    }
}
