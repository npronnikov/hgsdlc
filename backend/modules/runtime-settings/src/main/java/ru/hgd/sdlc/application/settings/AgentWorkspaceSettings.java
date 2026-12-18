package ru.hgd.sdlc.application.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

@Component
@RequiredArgsConstructor
public class AgentWorkspaceSettings implements AgentWorkspaceConfiguration {
    public static final String CODING_AGENT_KEY = "runtime.coding_agent";

    private final WorkerSettingQueries repository;
    private final SettingsNormalizer normalizer;
    private final AgentTemplateLoader templates;

    public String getRuntimeCodingAgent() {
        return repository.findById(CODING_AGENT_KEY)
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .map(normalizer::normalizeCodingAgent)
                .orElse("qwen");
    }

    public String getRuntimeAgentLaunchCommand(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(templates.agentLaunchCommandKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .filter(value -> !value.isBlank())
                .orElseGet(() -> templates.defaultAgentLaunchCommand(normalizedAgent));
    }

    public boolean isRuntimeAgentSettingsJsonEnabled(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(templates.agentSettingsJsonEnabledKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .map(String::trim)
                .filter(value -> !value.isBlank())
                .map(Boolean::parseBoolean)
                .orElse(false);
    }

    public String getRuntimeAgentSettingsJson(String codingAgent) {
        String normalizedAgent = normalizer.normalizeCodingAgent(codingAgent);
        return repository.findById(templates.agentSettingsJsonKey(normalizedAgent))
                .map(SystemSetting::getSettingValue)
                .orElse("");
    }
}
