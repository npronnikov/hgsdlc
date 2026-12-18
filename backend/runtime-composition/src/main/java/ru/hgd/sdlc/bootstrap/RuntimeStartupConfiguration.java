package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;

/** Enables startup admission and scheduled jobs in full application contexts. */
@EnableScheduling
public class RuntimeStartupConfiguration {
    @Bean
    ApplicationListener<ApplicationReadyEvent> runtimeLaunchAdmission(RuntimeStartupAdmission admission) {
        return event -> admission.applicationReady();
    }
}
