package ru.hgd.sdlc.bootstrap.identity;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.auth.IdentityCommandRoleCondition;
import ru.hgd.sdlc.application.auth.WorkerIdentityQueries;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerIdentityReadConfiguration.ReadOnlyWorker.class)
public class WorkerIdentityReadConfiguration {
    @Bean
    WorkerIdentityQueries workerIdentityQueries(AuthSessionRepository sessions, ApiKeyRepository apiKeys,
                                               PasswordEncoder passwordEncoder, UserIdentityQueries users) {
        return new WorkerIdentityQueries(sessions, apiKeys, passwordEncoder, users);
    }

    static final class ReadOnlyWorker implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !IdentityCommandRoleCondition.commandsAvailable(context.getEnvironment());
        }
    }
}
