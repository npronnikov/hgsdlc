package ru.hgd.sdlc.application.assistant.service;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Getter;
import lombok.Setter;

@Component
@ConfigurationProperties(prefix = "assistant.chat")
public class AssistantChatProperties {
    // LC-2: ASSISTANT chats inactive longer than this are soft-deleted by the sweep; 0 = keep forever.
    @Getter
    @Setter
    private int retentionDays = 30;
}
