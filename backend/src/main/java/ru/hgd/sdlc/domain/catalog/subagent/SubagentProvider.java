package ru.hgd.sdlc.domain.catalog.subagent;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Locale;

/** Agent identifier stored as the existing uppercase string, without a closed enum. */
public record SubagentProvider(String name) {
    public static final SubagentProvider QWEN = from("qwen");
    public static final SubagentProvider GIGACODE = from("gigacode");
    public static final SubagentProvider CLAUDE = from("claude");
    public static final SubagentProvider CODEX = from("codex");
    public static final SubagentProvider OPENCODE = from("opencode");

    public SubagentProvider {
        if (name == null || !name.trim().matches("[a-zA-Z][a-zA-Z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("Invalid coding_agent: " + name);
        }
        name = name.trim().replace('-', '_').toUpperCase(Locale.ROOT);
    }

    public static SubagentProvider from(String value) {
        return value == null ? null : new SubagentProvider(value);
    }

    public String id() {
        return name.toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return name;
    }

    @Converter
    public static class PersistenceConverter implements AttributeConverter<SubagentProvider, String> {
        @Override
        public String convertToDatabaseColumn(SubagentProvider value) {
            return value == null ? null : value.name();
        }

        @Override
        public SubagentProvider convertToEntityAttribute(String value) {
            return from(value);
        }
    }
}
