package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class ExternalAdapterSecretCleanupJob {
    private final ExternalAdapterConfigService configService;

    public void retryPending() {
        configService.retryPendingSecretCleanup();
    }
}
