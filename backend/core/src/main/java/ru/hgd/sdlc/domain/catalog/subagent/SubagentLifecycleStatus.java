package ru.hgd.sdlc.domain.catalog.subagent;

public enum SubagentLifecycleStatus {
    ACTIVE,
    DEPRECATED,
    RETIRED;

    public static SubagentLifecycleStatus from(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return SubagentLifecycleStatus.valueOf(value.trim().toUpperCase());
    }
}
