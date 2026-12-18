package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class RuntimeSchedulingConfig {
    private final RuntimeStartupAdmission startupAdmission;
    RuntimeSchedulingConfig(RuntimeStartupAdmission startupAdmission) {
        this.startupAdmission = startupAdmission;
    }

    @EventListener(ApplicationReadyEvent.class)
    void admitRecoveredRuntime() {
        startupAdmission.applicationReady();
    }
}
