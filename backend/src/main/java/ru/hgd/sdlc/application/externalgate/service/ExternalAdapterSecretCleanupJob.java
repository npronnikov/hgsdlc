package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ExternalAdapterSecretCleanupJob {
    private final ExternalAdapterConfigService configService;

    @Scheduled(fixedDelayString = "${runtime.external-gate.secret-cleanup-interval-ms:300000}",
            initialDelayString = "${runtime.external-gate.secret-cleanup-initial-delay-ms:300000}")
    public void retryPending() {
        configService.retryPendingSecretCleanup();
    }
}
