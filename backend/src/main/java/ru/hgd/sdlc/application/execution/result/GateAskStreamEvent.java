package ru.hgd.sdlc.application.execution.result;

public record GateAskStreamEvent(
        String type,
        Object data
) {
}
