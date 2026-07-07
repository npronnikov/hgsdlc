package ru.hgd.sdlc.domain.project;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Locale;

public enum ProjectRulesMaterializationPolicy {
    PROJECT_DEFINED,
    REPO_DEFINED;

    public static ProjectRulesMaterializationPolicy from(String value) {
        String normalized = TextUtil.normalize(value);
        if (normalized.isBlank()) {
            return REPO_DEFINED;
        }
        try {
            return valueOf(normalized.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported project rules materialization policy: " + value);
        }
    }
}
