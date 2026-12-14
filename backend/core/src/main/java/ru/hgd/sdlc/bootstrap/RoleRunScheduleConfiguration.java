package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedRunScheduleStateImpl;
import ru.hgd.sdlc.application.execution.port.out.RunCreationPreparation;
import ru.hgd.sdlc.application.execution.port.out.ScheduledRunPreparation;
import ru.hgd.sdlc.application.execution.service.RunScheduleService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService;

@Import({RunCreationConfiguration.class, OwnedRunAdmissionConfiguration.class, RunScheduleService.class,
        OwnedRunScheduleStateImpl.class, ExternalGateScheduleBindingService.class})
public class RoleRunScheduleConfiguration {
    @Bean
    ScheduledRunPreparation scheduledRunPreparation(RunCreationPreparation creation) {
        return creation::prepareRun;
    }
}
