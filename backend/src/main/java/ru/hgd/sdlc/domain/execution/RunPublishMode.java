package ru.hgd.sdlc.domain.execution;

import java.util.Arrays;
import java.util.Locale;

public enum RunPublishMode {
    BRANCH("branch", "Branch"),
    DIRECT_PUSH("direct_push", "Direct push"),
    PR("pr", "PR"),
    // Legacy value for older runs created before mode rename.
    LOCAL("local", "Local");

    private final String apiValue;
    private final String label;

    RunPublishMode(String apiValue, String label) {
        this.apiValue = apiValue;
        this.label = label;
    }

    public String apiValue() {
        return apiValue;
    }

    public String label() {
        return label;
    }

    public String displayName() {
        return label;
    }

    public static RunPublishMode fromApiValue(String value) {
        String normalized = value == null ? null : value.trim().toLowerCase(Locale.ROOT);
        if (normalized == null || normalized.isBlank()) {
            throw new IllegalArgumentException("publish_mode is required");
        }
        return Arrays.stream(values())
                .filter((mode) -> mode.apiValue.equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("publish_mode must be local, branch, direct_push or pr"));
    }
}
