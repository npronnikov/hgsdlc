package ru.hgd.sdlc.domain.catalog.subagent;

public enum SubagentProvider {
    QWEN,
    GIGACODE,
    CLAUDE,
    CODEX,
    OPENCODE;

    public static SubagentProvider from(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().replace('-', '_').toUpperCase();
        return SubagentProvider.valueOf(normalized);
    }
}
