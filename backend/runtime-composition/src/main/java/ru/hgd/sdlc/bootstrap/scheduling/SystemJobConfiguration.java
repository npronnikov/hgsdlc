package ru.hgd.sdlc.bootstrap.scheduling;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.auth.AuthService;

public class SystemJobConfiguration {
    @Bean
    JobRegistry jobRegistry(ConfigurableApplicationContext context) {
        var jobs = new JobRegistry(context);
        // Записывает в журнал действий сессии входа с истёкшим сроком, даже если с таким токеном больше не пришли.
        jobs.fixedDelay(SystemJobs.SESSION_EXPIRY_SWEEP, AuthService.class, auth -> auth::reportExpiredSessions);
        return jobs;
    }
}
