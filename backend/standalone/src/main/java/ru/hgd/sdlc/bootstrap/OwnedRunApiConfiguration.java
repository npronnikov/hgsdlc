package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, OwnedRunApiConfiguration.ApiRole.class})
@Import(OwnedRunStopService.class)
class OwnedRunApiConfiguration {
    @Bean
    @ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "api")
    ApplicationListener<ApplicationReadyEvent> apiLaunchAdmission(RuntimeStartupAdmission admission) {
        return event -> admission.applicationReady();
    }

    static final class ApiRole implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return ApplicationRole.read(context.getEnvironment()) != ApplicationRole.WORKER;
        }
    }
}
