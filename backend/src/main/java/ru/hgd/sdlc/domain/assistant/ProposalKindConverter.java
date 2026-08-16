package ru.hgd.sdlc.domain.assistant;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/** Keeps the varchar column storing the snake_case wireName (not the enum constant). */
@Converter
public class ProposalKindConverter implements AttributeConverter<ProposalKind, String> {

    @Override
    public String convertToDatabaseColumn(ProposalKind kind) {
        return kind == null ? null : kind.wireName();
    }

    @Override
    public ProposalKind convertToEntityAttribute(String raw) {
        return ProposalKind.fromWireName(raw);
    }
}
