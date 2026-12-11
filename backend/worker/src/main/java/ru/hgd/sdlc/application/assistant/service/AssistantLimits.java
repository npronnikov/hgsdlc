package ru.hgd.sdlc.application.assistant.service;

import ru.hgd.sdlc.application.assistant.port.out.AssistantSessionSettings;

import java.time.Duration;

// Turn-time limits only; other budget literals stay on their consumers to avoid a drifting second source of truth.
public record AssistantLimits(
        Duration turnTimeout,
        int maxSessions,
        int stalenessLargeBlockFloor,
        long stalenessMarginChars,
        int maxConcurrentTurnsPerUser
) {

    public static final int STALENESS_LARGE_BLOCK_FLOOR = 2048;

    public static final int MAX_CONCURRENT_TURNS_PER_USER = 1;

    public static AssistantLimits from(AssistantSessionSettings settings) {
        long marginChars = Math.round(
                (double) settings.getAssistantStalenessMarginTokens()
                        * settings.getAssistantCharsPerToken());
        return new AssistantLimits(
                Duration.ofSeconds(settings.getAssistantTurnTimeoutSeconds()),
                settings.getAssistantMaxSessions(),
                STALENESS_LARGE_BLOCK_FLOOR,
                marginChars,
                MAX_CONCURRENT_TURNS_PER_USER
        );
    }
}
