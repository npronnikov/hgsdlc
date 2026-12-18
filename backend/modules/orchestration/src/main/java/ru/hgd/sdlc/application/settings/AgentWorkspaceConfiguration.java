package ru.hgd.sdlc.application.settings;

/** Coding agent configuration consumed while preparing a Run workspace. */
public interface AgentWorkspaceConfiguration extends CodingAgentSettings {
    boolean isRuntimeAgentSettingsJsonEnabled(String codingAgent);

    String getRuntimeAgentSettingsJson(String codingAgent);
}
