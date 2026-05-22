package ru.hgd.sdlc.application.settings.result;

import java.time.Instant;
import java.util.UUID;

public record ScmProviderConfigResult(
        UUID id,
        String name,
        String scmProvider,
        String apiBaseUrl,
        String username,
        boolean tokenMasked,
        Instant createdAt,
        Instant updatedAt,
        long resourceVersion,
        boolean enabled
) {
}
