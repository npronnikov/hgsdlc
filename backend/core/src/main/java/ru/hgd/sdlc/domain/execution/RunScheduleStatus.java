package ru.hgd.sdlc.domain.execution;

import java.util.Arrays;

public enum RunScheduleStatus {
    ACTIVE("active"),
    PAUSED("paused");

    private final String apiValue;

    RunScheduleStatus(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static RunScheduleStatus fromApiValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("status is required");
        }
        return Arrays.stream(values())
                .filter((status) -> status.apiValue.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported schedule status: " + value));
    }
}
