package ru.hgd.sdlc.domain.execution;

import java.util.Map;

public record TokenUsage(
        long inputTokens,
        long outputTokens,
        long cachedInputTokens,
        long cacheCreationInputTokens,
        long cacheReadInputTokens,
        long reasoningOutputTokens,
        long totalTokens,
        boolean known,
        int knownNodeExecutions,
        int missingNodeExecutions,
        Map<String, Object> details
) {
    public TokenUsage {
        details = details == null ? Map.of() : Map.copyOf(details);
    }

    public static TokenUsage empty() {
        return new TokenUsage(0, 0, 0, 0, 0, 0, 0, false, 0, 0, Map.of());
    }

    public static TokenUsage unknown() {
        return new TokenUsage(0, 0, 0, 0, 0, 0, 0, false, 0, 1, Map.of());
    }

    public boolean isKnown() {
        return known;
    }

    public TokenUsage plus(TokenUsage other) {
        if (other == null) {
            return this;
        }
        long leftMultiplier = known ? 1 : 0;
        long rightMultiplier = other.known ? 1 : 0;
        return new TokenUsage(
                inputTokens * leftMultiplier + other.inputTokens * rightMultiplier,
                outputTokens * leftMultiplier + other.outputTokens * rightMultiplier,
                cachedInputTokens * leftMultiplier + other.cachedInputTokens * rightMultiplier,
                cacheCreationInputTokens * leftMultiplier + other.cacheCreationInputTokens * rightMultiplier,
                cacheReadInputTokens * leftMultiplier + other.cacheReadInputTokens * rightMultiplier,
                reasoningOutputTokens * leftMultiplier + other.reasoningOutputTokens * rightMultiplier,
                totalTokens * leftMultiplier + other.totalTokens * rightMultiplier,
                known || other.known,
                knownNodeExecutions + other.knownNodeExecutions,
                missingNodeExecutions + other.missingNodeExecutions,
                Map.of()
        );
    }
}
