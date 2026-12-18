package ru.hgd.sdlc.application.assistant.port.out;

public interface AssistantSessionSettings {
    String getRuntimeCodingAgent();

    int getAssistantMaxSessions();

    int getAssistantTurnTimeoutSeconds();

    int getAssistantCharsPerToken();

    int getAssistantStalenessMarginTokens();
}
