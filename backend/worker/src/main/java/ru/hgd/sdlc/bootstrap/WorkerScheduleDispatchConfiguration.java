package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

@Import({RoleRunScheduleConfiguration.class, RunScheduleDispatchJob.class})
public class WorkerScheduleDispatchConfiguration {
    @Bean
    WorkerScheduleLeadership workerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            SettingsRepository settings, PlatformTransactionManager transactions) {
        return new WorkerScheduleLeadership(session, registry, settings::findById, transactions);
    }

    @Bean
    ApplicationListener<ApplicationReadyEvent> workerScheduleAdmission(RuntimeStartupAdmission admission) {
        return event -> admission.applicationReady();
    }
}
