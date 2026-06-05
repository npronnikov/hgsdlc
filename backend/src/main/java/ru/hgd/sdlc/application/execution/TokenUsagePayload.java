package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record TokenUsagePayload(
        @JsonProperty("input_tokens") long inputTokens,
        @JsonProperty("output_tokens") long outputTokens,
        @JsonProperty("cached_input_tokens") long cachedInputTokens,
        @JsonProperty("cache_creation_input_tokens") long cacheCreationInputTokens,
        @JsonProperty("cache_read_input_tokens") long cacheReadInputTokens,
        @JsonProperty("reasoning_output_tokens") long reasoningOutputTokens,
        @JsonProperty("total_tokens") long totalTokens,
        @JsonProperty("known") boolean known,
        @JsonProperty("known_node_executions") int knownNodeExecutions,
        @JsonProperty("missing_node_executions") int missingNodeExecutions,
        @JsonProperty("details") Map<String, Object> details
) {
    public static TokenUsagePayload from(TokenUsage usage) {
        if (usage == null) {
            usage = TokenUsage.unknown();
        }
        return new TokenUsagePayload(
                usage.inputTokens(),
                usage.outputTokens(),
                usage.cachedInputTokens(),
                usage.cacheCreationInputTokens(),
                usage.cacheReadInputTokens(),
                usage.reasoningOutputTokens(),
                usage.totalTokens(),
                usage.known(),
                usage.knownNodeExecutions(),
                usage.missingNodeExecutions(),
                usage.details()
        );
    }

    public TokenUsage toDomain() {
        return new TokenUsage(
                inputTokens,
                outputTokens,
                cachedInputTokens,
                cacheCreationInputTokens,
                cacheReadInputTokens,
                reasoningOutputTokens,
                totalTokens,
                known,
                knownNodeExecutions,
                missingNodeExecutions,
                details
        );
    }
}
