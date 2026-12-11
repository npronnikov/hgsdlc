package ru.hgd.sdlc.domain.execution;

import java.util.Arrays;

public enum RunScheduleOverlapStrategy {
    SKIP("skip"),
    QUEUE_ONE("queue_one"),
    START_ANYWAY("start_anyway");

    private final String apiValue;

    RunScheduleOverlapStrategy(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static RunScheduleOverlapStrategy fromApiValue(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("overlap_strategy is required");
        }
        return Arrays.stream(values())
                .filter((strategy) -> strategy.apiValue.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported overlap_strategy: " + value));
    }
}
