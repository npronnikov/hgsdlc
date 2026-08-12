package ru.hgd.sdlc.adapters.plugin.assistant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantAcpAdapter implements AssistantAcpPort {

    private final AssistantAcpSessionStore sessionStore;

    @Override
    public String ask(String sessionKey, String message) {
        return sessionStore.ask(sessionKey, message);
    }

    @Override
    public String askStreaming(String sessionKey, String message, AcpTurnListener listener) {
        return sessionStore.askStreaming(sessionKey, message, listener);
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
}
