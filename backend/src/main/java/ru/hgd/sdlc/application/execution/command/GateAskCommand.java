package ru.hgd.sdlc.application.execution.command;

public record GateAskCommand(String question, String selectedDiff, String model, String sessionId) {
}
