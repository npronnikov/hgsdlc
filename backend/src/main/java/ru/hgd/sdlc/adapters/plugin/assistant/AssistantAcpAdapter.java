package ru.hgd.sdlc.adapters.plugin.assistant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantAcpAdapter implements AssistantAcpPort {

    private final AssistantAcpSessionStore sessionStore;
    private final RunModelResolutionService runModelResolutionService;
    private final SettingsService settingsService;

    @Override
    public String ask(String sessionKey, String message, String model) {
        return sessionStore.ask(sessionKey, message, model);
    }

    @Override
    public String askStreaming(String sessionKey, String message, String model, AcpTurnListener listener) {
        return sessionStore.askStreaming(sessionKey, message, model, listener);
    }

    @Override
    public AssistantChatModels chatModels(String sessionKey) {
        return sessionStore.chatModels(sessionKey);
    }

    // Reuses the shared per-agent catalog behind the settings page (cached, probed and
    // invalidated together with run launches) — no assistant-specific second catalog.
    // currentModelId seeds the selector with the platform default (default_coding_model);
    // null = no platform default, the placeholder shows until the user or session picks.
    @Override
    public AssistantChatModels chatModelCatalog() {
        try {
            List<AssistantChatModels.Model> models = runModelResolutionService.loadModels(catalogAgent())
                    .stream()
                    .map(m -> new AssistantChatModels.Model(m.modelId(), m.name(), m.description()))
                    .toList();
            if (models.isEmpty()) {
                return AssistantChatModels.empty();
            }
            String defaultModel = TextUtil.trimToNull(settingsService.getRuntimeSettings().defaultCodingModel());
            boolean knownDefault = defaultModel != null && models.stream()
                    .anyMatch(m -> defaultModel.equals(m.modelId()));
            return new AssistantChatModels(models, knownDefault ? defaultModel : null);
        } catch (RuntimeException ex) {
            // Probe failure (agent offline, process limit reached) must not 500 the selector:
            // an empty list keeps it enabled with its hint, turns warm it up later.
            log.debug("assistant model catalog unavailable: {}", ex.toString());
            return AssistantChatModels.empty();
        }
    }

    // Same agent-resolution semantics as AssistantAcpSessionStore.agentName(): unset -> claude,
    // unsupported stored value -> qwen, so the catalog probe key matches live sessions.
    private String catalogAgent() {
        String agent = TextUtil.trimToNull(settingsService.getRuntimeCodingAgent());
        return agent == null ? "claude" : CodingAgents.isSupported(agent) ? agent : "qwen";
    }

    @Override
    public void cancel(String sessionKey) {
        sessionStore.cancel(sessionKey);
    }

    @Override
    public void evict(String sessionKey) {
        sessionStore.evict(sessionKey);
    }

    @Override
    public TurnContext acquire(String sessionKey) {
        return sessionStore.acquire(sessionKey);
    }

    @Override
    public boolean tryAcquireUserTurn(String userId) {
        return sessionStore.tryAcquireUserTurn(userId);
    }

    @Override
    public void releaseUserTurn(String userId) {
        sessionStore.releaseUserTurn(userId);
    }

    @Override
    public void replaceBenchmarkArtifacts(String sessionKey, java.util.Map<String, String> files) {
        sessionStore.replaceBenchmarkArtifacts(sessionKey, files);
    }

    @Override
    public void refreshAdminArtifacts(String sessionKey) {
        sessionStore.refreshAdminArtifacts(sessionKey);
    }
}
