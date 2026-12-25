package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonValue;

// fromString is lenient: unknown/blank collapses to UNKNOWN and never throws.
@JsonIgnoreProperties(ignoreUnknown = true)
public enum AssistantScreen {
    ANALYTICS,
    OVERVIEW,
    PROJECTS,
    PROJECT_SETTINGS,
    AUTONOMY,
    FLOWS,
    FLOW_EDITOR,
    FLOW_DEBUG,
    SKILLS,
    SKILL_EDITOR,
    SUBAGENTS,
    SUBAGENT_EDITOR,
    REQUESTS,
    BENCHMARK,
    PRODUCT_PIPELINE,
    RUN_LAUNCH,
    SCHEDULE,
    RUN_CONSOLE,
    GATES_INBOX,
    HUMAN_GATE,
    AUDIT_RUNTIME,
    AUDIT_AGENT,
    AUDIT_REVIEW,
    PROMPT_PACKAGE,
    ARTIFACTS,
    DELTA_SUMMARY,
    SETTINGS,
    USERS,
    USER_ACTIVITY,
    UNKNOWN;

    @JsonCreator
    public static AssistantScreen fromString(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        String normalized = raw.trim().replace('-', '_').toUpperCase();
        if (normalized.isEmpty()) {
            return UNKNOWN;
        }
        try {
            return AssistantScreen.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            return UNKNOWN;
        }
    }

    @JsonValue
    @Override
    public String toString() {
        return name();
    }
}
