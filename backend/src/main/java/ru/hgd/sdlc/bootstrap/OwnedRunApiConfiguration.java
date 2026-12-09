package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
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
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.service.OwnedGateAdmission;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRuntimeSchedule;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "hgsdlc.worker.enabled", havingValue = "true")
@Conditional(OwnedRunApiConfiguration.ApiRole.class)
@Import({OwnedRunAdmission.class, OwnedGateAdmission.class, OwnedRunStopService.class})
class OwnedRunApiConfiguration {
    @Bean
    OwnedRunAdmission.PlacementRequirements ownedPlacementRequirements(
            @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile, SystemSettingStore settings) {
        if (executionProfile.isBlank() || executionProfile.length() > 255) {
            throw new IllegalArgumentException("hgsdlc.worker.execution-profile-key must contain 1 to 255 characters");
        }
        var snapshot = new WorkerExecutionSettings(settings);
        return () -> new OwnedRunAdmission.Requirements(executionProfile,
                snapshot.revision().orElseThrow(() -> new RunWorkerUnavailableException("Worker settings revision is unavailable")),
                WorkerRuntimeSchedule.heartbeatStaleAfter(settings));
    }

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
