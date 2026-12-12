package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleLeadership;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

class WorkerScheduleLeadershipConfiguration {
    @Bean
    WorkerScheduleLeadership workerScheduleLeadership(WorkerRegistrationSession session, WorkerRegistryRepository registry,
            SettingsRepository settings, PlatformTransactionManager transactions) {
        return new WorkerScheduleLeadership(session, registry, settings::findById, transactions);
    }
}
