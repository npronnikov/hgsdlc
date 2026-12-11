package ru.hgd.sdlc.application.assistant.port.in;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface AssistantConversationAccess {
    Registration bind(UUID id, User user, ChatContext context);

    void requireLocal(UUID id, User user, Identity addressed, ChatContext context);
}
