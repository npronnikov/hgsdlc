package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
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
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.SystemSettingStore;

@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.Managed.class, OwnedRunAdmissionConfiguration.AdmissionRole.class})
@Import({OwnedRunAdmission.class, OwnedGateAdmission.class})
class OwnedRunAdmissionConfiguration {
    @Bean
    OwnedRunAdmission.PlacementRequirements ownedPlacementRequirements(
            @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile, SystemSettingStore settings) {
        if (executionProfile.isBlank() || executionProfile.length() > 255) {
            throw new IllegalArgumentException("hgsdlc.worker.execution-profile-key must contain 1 to 255 characters");
        }
        var snapshot = new WorkerExecutionSettings(settings);
        return () -> new OwnedRunAdmission.Requirements(executionProfile,
                snapshot.revision().orElseThrow(() -> new RunWorkerUnavailableException("Worker settings revision is unavailable")),
                WorkerScheduleTimers.heartbeatStaleAfter(settings::findSetting));
    }

    static final class AdmissionRole implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var environment = context.getEnvironment();
            return ApplicationRole.read(environment) != ApplicationRole.WORKER
                    || WorkerExecutionMode.from(environment).schemaV2();
        }
    }
}
