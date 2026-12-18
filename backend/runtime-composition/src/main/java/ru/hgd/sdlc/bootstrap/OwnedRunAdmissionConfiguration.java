package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

@Configuration(proxyBeanMethods = false)
@Import(OwnedRunAdmission.class)
public class OwnedRunAdmissionConfiguration {
    @Bean
    OwnedRunAdmission.PlacementRequirements ownedPlacementRequirements(
            @Value("${hgsdlc.worker.execution-profile-key}") String executionProfile, WorkerSettingQueries settings) {
        if (executionProfile.isBlank() || executionProfile.length() > 255) {
            throw new IllegalArgumentException("hgsdlc.worker.execution-profile-key must contain 1 to 255 characters");
        }
        var snapshot = new WorkerExecutionSettings(settings::findById);
        return () -> new OwnedRunAdmission.Requirements(executionProfile,
                snapshot.revision().orElseThrow(() -> new RunWorkerUnavailableException("Worker settings revision is unavailable")),
                WorkerScheduleTimers.heartbeatStaleAfter(settings::findById));
    }
}
