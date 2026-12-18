package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import ru.hgd.sdlc.application.assistant.port.out.AssistantSessionSettings;
import ru.hgd.sdlc.application.settings.AcpCapacityLimits;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

@RequiredArgsConstructor
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerAssistantSessionSettings implements AssistantSessionSettings {
    private final AgentWorkspaceSettings agents;
    private final WorkerSettingQueries settings;

    @Override
    public String getRuntimeCodingAgent() {
        return agents.getRuntimeCodingAgent();
    }

    @Override
    public int getAssistantMaxSessions() {
        return read(AcpCapacityLimits.ASSISTANT_MAX_SESSIONS_KEY, 2);
    }

    @Override
    public int getAssistantTurnTimeoutSeconds() {
        return read("runtime.assistant_turn_timeout_seconds", 600);
    }

    @Override
    public int getAssistantCharsPerToken() {
        return read("runtime.assistant_chars_per_token", 3);
    }

    @Override
    public int getAssistantStalenessMarginTokens() {
        return read("runtime.assistant_staleness_margin_tokens", 130_000);
    }

    private int read(String key, int fallback) {
        return settings.findById(key).map(SystemSetting::getSettingValue).filter(value -> !value.isBlank())
                .map(Integer::parseInt).orElse(fallback);
    }
}
