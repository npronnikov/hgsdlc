package ru.hgd.sdlc.application.assistant.port.out;

/** Current age-based retention in days (zero disables only age-based expiry). */
@FunctionalInterface
public interface AssistantChatRetentionPolicy {
    int retentionDays();
}
