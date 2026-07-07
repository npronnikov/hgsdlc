package ru.hgd.sdlc.domain.publication;

public enum PublicationEntityType {
    SKILL,
    SUBAGENT,
    RULE,
    FLOW;

    public static PublicationEntityType from(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("entity_type is required");
        }
        return PublicationEntityType.valueOf(value.trim().toUpperCase());
    }
}
