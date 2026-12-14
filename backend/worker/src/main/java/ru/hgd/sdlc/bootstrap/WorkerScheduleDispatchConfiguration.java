package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.RunScheduleDispatchJob;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;

@Import({RoleRunScheduleConfiguration.class, RunScheduleDispatchJob.class, WorkerScheduleLeadershipConfiguration.class})
public class WorkerScheduleDispatchConfiguration {
    @Bean
    ApplicationListener<ApplicationReadyEvent> workerScheduleAdmission(RuntimeStartupAdmission admission) {
        return event -> admission.applicationReady();
    }
}
