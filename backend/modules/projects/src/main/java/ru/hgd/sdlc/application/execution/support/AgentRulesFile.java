package ru.hgd.sdlc.application.execution.support;

import java.util.Map;
import java.util.Set;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class AgentRulesFile {

    private static final Map<String, String> TARGETS = Map.of(
            "claude", "CLAUDE.md",
            "qwen", "QWEN.md",
            "gigacode", "GIGACODE.md",
            "codex", "AGENTS.md");

    private AgentRulesFile() {
    }

    public static Set<String> providers() {
        return TARGETS.keySet();
    }

    public static String forAgent(String codingAgent) {
        String target = TARGETS.get(TextUtil.normalize(codingAgent));
        if (target == null) {
            throw new ValidationException("Unsupported coding_agent: " + codingAgent);
        }
        return target;
    }
}
