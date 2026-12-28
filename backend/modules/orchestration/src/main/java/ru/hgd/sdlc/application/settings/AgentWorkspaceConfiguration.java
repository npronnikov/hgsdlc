package ru.hgd.sdlc.application.settings;

/** Coding agent configuration consumed while preparing a Run workspace. */
public interface AgentWorkspaceConfiguration extends CodingAgentSettings {
    String getRuntimeAgentSettingsJson(String codingAgent);
}
