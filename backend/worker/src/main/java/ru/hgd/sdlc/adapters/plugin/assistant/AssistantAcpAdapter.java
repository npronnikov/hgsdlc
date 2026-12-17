package ru.hgd.sdlc.adapters.plugin.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantModelCatalog;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;


@Component
@RequiredArgsConstructor
public class AssistantAcpAdapter implements AssistantAcpPort {

    private final AssistantAcpSessionStore sessionStore;
    private final AssistantModelCatalog catalog;

    @Override
    public Turn openTurn(String sessionKey) {
        return sessionStore.openTurn(sessionKey);
    }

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

    @Override
    public AssistantChatModels chatModelCatalog() {
        return catalog.models();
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
