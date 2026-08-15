package ru.hgd.sdlc.application.assistant.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public enum AssistantEventType {
    PROPOSAL("proposal"),
    PROPOSAL_DECIDED("proposal_decided");
    @Getter
    private final String wireName;
}
