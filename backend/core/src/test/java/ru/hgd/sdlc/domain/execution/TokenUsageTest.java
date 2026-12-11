package ru.hgd.sdlc.domain.execution;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Map;

class TokenUsageTest {

    @Test
    void plusSumsKnownUsageAndMissingExecutions() {
        TokenUsage left = new TokenUsage(
                100,
                40,
                5,
                3,
                2,
                11,
                140,
                true,
                1,
                0,
                Map.of("source", "left")
        );
        TokenUsage right = new TokenUsage(
                50,
                10,
                7,
                0,
                1,
                4,
                60,
                true,
                1,
                2,
                Map.of("source", "right")
        );

        TokenUsage total = left.plus(right);

        Assertions.assertTrue(total.known());
        Assertions.assertEquals(150, total.inputTokens());
        Assertions.assertEquals(50, total.outputTokens());
        Assertions.assertEquals(12, total.cachedInputTokens());
        Assertions.assertEquals(3, total.cacheCreationInputTokens());
        Assertions.assertEquals(3, total.cacheReadInputTokens());
        Assertions.assertEquals(15, total.reasoningOutputTokens());
        Assertions.assertEquals(200, total.totalTokens());
        Assertions.assertEquals(2, total.knownNodeExecutions());
        Assertions.assertEquals(2, total.missingNodeExecutions());
    }

    @Test
    void plusKeepsAggregatePartialWhenOtherUsageUnknown() {
        TokenUsage known = new TokenUsage(
                20,
                30,
                0,
                0,
                0,
                0,
                50,
                true,
                1,
                0,
                Map.of()
        );

        TokenUsage total = known.plus(TokenUsage.unknown());

        Assertions.assertTrue(total.known());
        Assertions.assertEquals(20, total.inputTokens());
        Assertions.assertEquals(30, total.outputTokens());
        Assertions.assertEquals(50, total.totalTokens());
        Assertions.assertEquals(1, total.knownNodeExecutions());
        Assertions.assertEquals(1, total.missingNodeExecutions());
    }
}
