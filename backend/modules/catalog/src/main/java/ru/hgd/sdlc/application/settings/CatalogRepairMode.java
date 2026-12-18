package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Locale;

public enum CatalogRepairMode {
    PULL_REMOTE("pull_remote"),
    FULL_REPAIR("full_repair");

    private final String apiValue;

    CatalogRepairMode(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static CatalogRepairMode from(String raw) {
        if (raw == null || raw.isBlank()) {
            return PULL_REMOTE;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "pull_remote", "pull-remote", "pull", "upsert" -> PULL_REMOTE;
            case "full_repair", "full-repair", "from_scratch", "from-scratch", "scratch", "reset" -> FULL_REPAIR;
            default -> throw new ValidationException("repair mode must be pull_remote or full_repair");
        };
    }
}
