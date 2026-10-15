package ru.hgd.sdlc.domain.catalog.skill;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Locale;

/** Agent identifier stored as the existing uppercase string, without a closed enum. */
public record SkillProvider(String name) {
    public static final SkillProvider QWEN = from("qwen");
    public static final SkillProvider GIGACODE = from("gigacode");
    public static final SkillProvider CLAUDE = from("claude");
    public static final SkillProvider CODEX = from("codex");
    public static final SkillProvider OPENCODE = from("opencode");

    public SkillProvider {
        if (name == null || !name.trim().matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Invalid coding_agent: " + name);
        }
        name = name.trim().replace('-', '_').toUpperCase(Locale.ROOT);
    }

    public static SkillProvider from(String value) {
        return value == null ? null : new SkillProvider(value);
    }

    public String id() {
        return name.toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return name;
    }

    @Converter
    public static class PersistenceConverter implements AttributeConverter<SkillProvider, String> {
        @Override
        public String convertToDatabaseColumn(SkillProvider value) {
            return value == null ? null : value.name();
        }

        @Override
        public SkillProvider convertToEntityAttribute(String value) {
            return from(value);
        }
    }
}
