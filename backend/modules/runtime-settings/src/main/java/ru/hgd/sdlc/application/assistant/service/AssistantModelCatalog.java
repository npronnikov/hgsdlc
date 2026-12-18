package ru.hgd.sdlc.application.assistant.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.port.in.AssistantModelCatalogQuery;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.execution.support.CodingAgents;

@Component
public class AssistantModelCatalog implements AssistantModelCatalogQuery {
    private static final Logger log = LoggerFactory.getLogger(AssistantModelCatalog.class);

    private final AgentWorkspaceSettings agents;
    private final WorkerExecutionSettings settings;
    private final RunModelResolutionService models;

    public AssistantModelCatalog(AgentWorkspaceSettings agents, WorkerSettingQueries settings,
            RunModelResolutionService models) {
        this.agents = agents;
        this.settings = new WorkerExecutionSettings(settings::findById);
        this.models = models;
    }

    public AssistantChatModels models() {
        try {
            String agent = TextUtil.trimToNull(agents.getRuntimeCodingAgent());
            String catalogAgent = agent == null ? "claude" : CodingAgents.isSupported(agent) ? agent : "qwen";
            var available = models.loadModels(catalogAgent).stream()
                    .map(model -> new AssistantChatModels.Model(model.modelId(), model.name(), model.description()))
                    .toList();
            if (available.isEmpty()) {
                return AssistantChatModels.empty();
            }
            String defaultModel = TextUtil.trimToNull(settings.defaultCodingModel());
            boolean knownDefault = defaultModel != null && available.stream()
                    .anyMatch(model -> defaultModel.equals(model.modelId()));
            return new AssistantChatModels(available, knownDefault ? defaultModel : null);
        } catch (RuntimeException unavailable) {
            log.debug("assistant model catalog unavailable: {}", unavailable.toString());
            return AssistantChatModels.empty();
        }
    }
}
