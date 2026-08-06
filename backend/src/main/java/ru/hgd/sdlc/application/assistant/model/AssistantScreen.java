package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Canonical assistant screen identifiers. The set is shared verbatim with the
 * frontend floor; {@link #fromString(String)} is lenient (unknown/blank screens
 * collapse to {@link #UNKNOWN} and never throw) so a stale client can never
 * break the round-trip. Round-trip only: the value is never branched on.
 */
public enum AssistantScreen {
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
    BENCHMARK,
    BENCHMARK_LAB,
    SETTINGS,
    USERS,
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
