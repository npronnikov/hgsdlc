package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class AgentRulesFile {

    private AgentRulesFile() {
    }

    public static String forAgent(String codingAgent) {
        return switch (TextUtil.normalize(codingAgent)) {
            case "claude" -> "CLAUDE.md";
            case "qwen" -> "QWEN.md";
            case "gigacode" -> "GIGACODE.md";
            case "codex", "opencode" -> "AGENTS.md";
            default -> throw new ValidationException("Unsupported coding_agent: " + codingAgent);
        };
    }
}
