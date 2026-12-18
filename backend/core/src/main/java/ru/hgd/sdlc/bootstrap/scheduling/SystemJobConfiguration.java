package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.auth.AuthService;

public class SystemJobConfiguration {
    @Bean
    JobRegistry jobRegistry(ConfigurableApplicationContext context) {
        var jobs = new JobRegistry(context);
        jobs.cron(SystemJobs.ASSISTANT_CHAT_EXPIRY, AssistantChatService.class, chat -> chat::sweepExpiredConversations);
        jobs.fixedDelay(SystemJobs.SESSION_EXPIRY_SWEEP, AuthService.class, auth -> auth::reportExpiredSessions);
        return jobs;
    }
}
