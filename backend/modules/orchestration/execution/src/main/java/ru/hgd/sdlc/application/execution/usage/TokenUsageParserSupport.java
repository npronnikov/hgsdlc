package ru.hgd.sdlc.application.execution.usage;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.util.Map;

public final class TokenUsageParserSupport {
    private TokenUsageParserSupport() {}

    public static TokenUsage parseOpenAiUsage(JsonNode usageNode) {
        if (usageNode == null || usageNode.isMissingNode() || usageNode.isNull()) {
            return TokenUsage.unknown();
        }
        boolean hasAny = hasAnyField(
                usageNode,
                "input_tokens",
                "output_tokens",
                "cached_input_tokens",
                "cache_creation_input_tokens",
                "cache_read_input_tokens",
                "reasoning_output_tokens",
                "total_tokens"
        );
        if (!hasAny) {
            return TokenUsage.unknown();
        }
        long input = longValue(usageNode, "input_tokens");
        long output = longValue(usageNode, "output_tokens");
        long cached = longValue(usageNode, "cached_input_tokens");
        long cacheCreation = longValue(usageNode, "cache_creation_input_tokens");
        long cacheRead = longValue(usageNode, "cache_read_input_tokens");
        long reasoning = longValue(usageNode, "reasoning_output_tokens");
        long total = usageNode.hasNonNull("total_tokens") ? usageNode.path("total_tokens").asLong() : input + output;
        return new TokenUsage(
                input,
                output,
                cached,
                cacheCreation,
                cacheRead,
                reasoning,
                total,
                true,
                1,
                0,
                Map.of()
        );
    }

    public static TokenUsage parseAcpUsage(JsonNode usageNode) {
        TokenUsage openAiUsage = parseOpenAiUsage(usageNode);
        if (openAiUsage.known()) {
            return openAiUsage;
        }
        if (usageNode == null || usageNode.isMissingNode() || usageNode.isNull()) {
            return TokenUsage.unknown();
        }
        boolean hasAny = hasAnyField(
                usageNode,
                "inputTokens",
                "outputTokens",
                "totalTokens",
                "thoughtTokens",
                "cachedReadTokens"
        );
        if (!hasAny) {
            return TokenUsage.unknown();
        }
        long input = longValue(usageNode, "inputTokens");
        long output = longValue(usageNode, "outputTokens");
        long total = usageNode.hasNonNull("totalTokens") ? usageNode.path("totalTokens").asLong() : input + output;
        return new TokenUsage(
                input,
                output,
                0,
                0,
                longValue(usageNode, "cachedReadTokens"),
                longValue(usageNode, "thoughtTokens"),
                total,
                true,
                1,
                0,
                Map.of()
        );
    }

    public static TokenUsage parseStatsModelsUsage(JsonNode tokensNode) {
        if (tokensNode == null || tokensNode.isMissingNode() || tokensNode.isNull()) {
            return TokenUsage.unknown();
        }
        boolean hasAny = hasAnyField(tokensNode, "input", "output", "total", "input_tokens", "output_tokens", "total_tokens");
        if (!hasAny) {
            return TokenUsage.unknown();
        }
        long input = firstLongValue(tokensNode, "input_tokens", "input");
        long output = firstLongValue(tokensNode, "output_tokens", "output");
        long total = hasAnyField(tokensNode, "total_tokens", "total")
                ? firstLongValue(tokensNode, "total_tokens", "total")
                : input + output;
        return new TokenUsage(
                input,
                output,
                0,
                0,
                0,
                0,
                total,
                true,
                1,
                0,
                Map.of()
        );
    }

    public static boolean hasAnyField(JsonNode node, String... fieldNames) {
        if (node == null) {
            return false;
        }
        for (String fieldName : fieldNames) {
            if (node.has(fieldName) && !node.path(fieldName).isNull()) {
                return true;
            }
        }
        return false;
    }

    public static long longValue(JsonNode node, String fieldName) {
        return node != null && node.hasNonNull(fieldName) ? node.path(fieldName).asLong() : 0L;
    }

    public static long firstLongValue(JsonNode node, String... fieldNames) {
        for (String fieldName : fieldNames) {
            if (node != null && node.hasNonNull(fieldName)) {
                return node.path(fieldName).asLong();
            }
        }
        return 0L;
    }
}
