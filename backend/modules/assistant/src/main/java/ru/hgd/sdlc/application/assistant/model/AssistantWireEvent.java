package ru.hgd.sdlc.application.assistant.model;

/** Owner-scoped transport projection; frame type and JSON retain the existing assistant wire contract. */
public record AssistantWireEvent(AssistantEventType type, String json) {}
