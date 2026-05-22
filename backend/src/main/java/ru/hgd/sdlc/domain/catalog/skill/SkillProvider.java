package ru.hgd.sdlc.domain.catalog.skill;

public enum SkillProvider {
    QWEN,
    GIGACODE,
    CLAUDE,
    CODEX,
    OPENCODE;

    public static SkillProvider from(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().replace('-', '_').toUpperCase();
        return SkillProvider.valueOf(normalized);
    }
}
