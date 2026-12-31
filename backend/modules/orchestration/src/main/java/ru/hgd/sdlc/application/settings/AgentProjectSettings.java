package ru.hgd.sdlc.application.settings;

@FunctionalInterface
public interface AgentProjectSettings {
    /** Null removes a managed settings file from this workspace. */
    String settingsJson(String codingAgent);
}
