package ru.hgd.sdlc.application.settings.port.in;

import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.query.GetRuntimeAgentCommandQuery;
import ru.hgd.sdlc.application.settings.query.GetRuntimeSettingsQuery;
import ru.hgd.sdlc.application.settings.query.ListPublishModesQuery;

import java.util.List;

public interface SettingsQueryUseCase {
    boolean isSupportedCodingAgent(String codingAgent);

    SettingsService.RuntimeSettings getRuntimeSettings(GetRuntimeSettingsQuery query);

    SettingsService.AgentCommandResult getRuntimeAgentCommand(GetRuntimeAgentCommandQuery query);

    List<SettingsService.PublishModeOption> listAvailablePublishModes(ListPublishModesQuery query);
}
