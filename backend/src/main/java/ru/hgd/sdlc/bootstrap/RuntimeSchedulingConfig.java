package ru.hgd.sdlc.bootstrap;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore;
import ru.hgd.sdlc.application.execution.service.RuntimeStartupAdmission;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class RuntimeSchedulingConfig {
    private final RuntimeStartupAdmission startupAdmission;
    private final AssistantAcpSessionStore assistantSessions;

    RuntimeSchedulingConfig(RuntimeStartupAdmission startupAdmission, AssistantAcpSessionStore assistantSessions) {
        this.startupAdmission = startupAdmission;
        this.assistantSessions = assistantSessions;
    }

    @PostConstruct
    void recoverAssistantWorkspaces() {
        assistantSessions.cleanupOrphanWorkspaces();
    }

    @EventListener(ApplicationReadyEvent.class)
    void admitRecoveredRuntime() {
        startupAdmission.applicationReady();
    }
}
