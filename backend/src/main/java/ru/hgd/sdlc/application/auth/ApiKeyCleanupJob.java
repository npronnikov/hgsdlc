package ru.hgd.sdlc.application.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Component
public class ApiKeyCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(ApiKeyCleanupJob.class);

    private final ApiKeyRepository repository;

    public ApiKeyCleanupJob(ApiKeyRepository repository) {
        this.repository = repository;
    }

    // Delete keys that have been revoked AND expired for more than 30 days
    @Scheduled(cron = "0 0 3 * * *")
    public void cleanupExpiredRevokedKeys() {
        Instant threshold = Instant.now().minus(30, ChronoUnit.DAYS);
        try {
            repository.deleteExpiredRevokedBefore(threshold);
            log.info("api_key_cleanup_completed threshold={}", threshold);
        } catch (RuntimeException ex) {
            log.error("api_key_cleanup_failed threshold={}", threshold, ex);
        }
    }
}
