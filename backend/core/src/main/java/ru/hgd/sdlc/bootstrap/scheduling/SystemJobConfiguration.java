package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;

public class SystemJobConfiguration {
    @Bean
    JobRegistry jobRegistry(ConfigurableApplicationContext context) {
        var jobs = new JobRegistry(context);
        if (jobs.legacyTimers()) {
            jobs.cron(SystemJobs.ASSISTANT_CHAT_EXPIRY, AssistantChatService.class, chat -> chat::sweepExpiredConversations);
        }
        return jobs;
    }
}
