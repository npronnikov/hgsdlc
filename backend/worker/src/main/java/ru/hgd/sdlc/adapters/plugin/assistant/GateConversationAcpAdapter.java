package ru.hgd.sdlc.adapters.plugin.assistant;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.port.out.GateConversationAcp;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class GateConversationAcpAdapter implements GateConversationAcp {
    private final AssistantAcpPort assistant;
    private final Set<UUID> activeConversations = ConcurrentHashMap.newKeySet();

    GateConversationAcpAdapter(AssistantAcpPort assistant) {
        this.assistant = assistant;
    }

    @Override
    public String mask(String prompt) {
        return ru.hgd.sdlc.application.assistant.service.SecretRedactor.redact(prompt);
    }

    @Override
    public String prompt(UUID conversationId, String prompt, String model, AcpTurnListener listener) {
        if (!activeConversations.add(conversationId)) {
            throw new AcpRuntimeException("ACP_TURN_ALREADY_ACTIVE", "Another turn is active in this Gate conversation");
        }
        try (var turn = assistant.openTurn(conversationId.toString())) {
            return assistant.askStreaming(conversationId.toString(), prompt, model, listener);
        } finally {
            activeConversations.remove(conversationId);
        }
    }

    @Override
    public AcpSessionModels models(UUID conversationId) {
        var models = conversationId == null ? assistant.chatModelCatalog()
                : assistant.chatModels(conversationId.toString());
        if (conversationId != null && models.availableModels().isEmpty()) {
            var catalog = assistant.chatModelCatalog();
            models = new ru.hgd.sdlc.application.assistant.model.AssistantChatModels(catalog.availableModels(),
                    models.currentModelId() == null ? catalog.currentModelId() : models.currentModelId());
        }
        return new AcpSessionModels(models.availableModels().stream()
                .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description())).toList(),
                models.currentModelId());
    }

    @Override
    public void cancel(UUID conversationId) {
        assistant.cancel(conversationId.toString());
    }
}
