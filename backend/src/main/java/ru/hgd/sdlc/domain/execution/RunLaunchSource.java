package ru.hgd.sdlc.domain.execution;

import java.util.Locale;

public enum RunLaunchSource {
    PRODUCT_UI("product_ui"),
    RUN_CONSOLE("run_console"),
    FLOW_DEBUGGER("flow_debugger"),
    SCHEDULE("schedule"),
    EXTERNAL_API("external_api"),
    BENCHMARK("benchmark");

    private final String apiValue;

    RunLaunchSource(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static RunLaunchSource fromApiValue(String rawValue) {
        if (rawValue == null || rawValue.isBlank()) {
            throw new IllegalArgumentException("launch_source is required");
        }
        String normalized = rawValue.trim().toLowerCase(Locale.ROOT);
        for (RunLaunchSource value : values()) {
            if (value.apiValue.equals(normalized)) {
                return value;
            }
        }
        throw new IllegalArgumentException("Unsupported launch_source: " + rawValue);
    }
}
