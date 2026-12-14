package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Map;

public interface AssistantTurnArtifacts {
    Map<String, String> files(ChatContext context, User user);
}
