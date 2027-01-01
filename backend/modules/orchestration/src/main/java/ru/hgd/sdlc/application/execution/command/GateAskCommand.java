package ru.hgd.sdlc.application.execution.command;

import java.util.UUID;

public record GateAskCommand(String question, String selectedDiff, String model, UUID conversationId,
                             String idempotencyKey) {}
