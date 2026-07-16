package ru.hgd.sdlc.adapters.plugin.agent;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class CodexCodingAgentStrategyTest {

    @Test
    void codexUsesAgentsMdRulesFile() {
        CodexCodingAgentStrategy strategy = new CodexCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );

        Assertions.assertEquals("AGENTS.md", strategy.rulesFileName());
    }

    @Test
    void codingAgentIdIsCodex() {
        CodexCodingAgentStrategy strategy = new CodexCodingAgentStrategy(
                null,
                null,
                null,
                null,
                null,
                null,
                null
        );

        Assertions.assertEquals("codex", strategy.codingAgent());
    }
}
