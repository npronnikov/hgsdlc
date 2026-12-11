package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.domain.shared.util.TextUtil;

public final class SubagentFileTarget {
    private SubagentFileTarget() {
    }

    public static String directoryFor(String codingAgent) {
        return "agents";
    }

    public static String fileNameFor(String codingAgent, String subagentId) {
        String normalizedAgent = TextUtil.normalize(codingAgent);
        String normalizedId = subagentId == null ? "" : subagentId.trim();
        return "codex".equals(normalizedAgent) ? normalizedId + ".toml" : normalizedId + ".md";
    }
}
