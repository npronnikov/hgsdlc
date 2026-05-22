package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.domain.execution.TokenUsage;

public record CompactTokenUsagePayload(
        @JsonProperty("input_tokens") long inputTokens,
        @JsonProperty("output_tokens") long outputTokens,
        @JsonProperty("total_tokens") long totalTokens
) {
    public static CompactTokenUsagePayload from(TokenUsage usage) {
        TokenUsage resolved = usage == null ? TokenUsage.unknown() : usage;
        return new CompactTokenUsagePayload(
                resolved.inputTokens(),
                resolved.outputTokens(),
                resolved.totalTokens()
        );
    }
}
