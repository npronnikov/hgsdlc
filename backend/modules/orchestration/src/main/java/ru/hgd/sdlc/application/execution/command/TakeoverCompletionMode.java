package ru.hgd.sdlc.application.execution.command;

import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

public enum TakeoverCompletionMode {
    APPROVE_AND_CONTINUE("approve_and_continue"),
    RETURN_TO_GATE("return_to_gate");

    private final String apiValue;

    TakeoverCompletionMode(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public boolean approvesGate() {
        return this == APPROVE_AND_CONTINUE;
    }

    public static TakeoverCompletionMode fromApiValue(String value) {
        String normalized = TextUtil.trimToNull(value);
        if (normalized == null || "approve_and_continue".equals(normalized)) {
            return APPROVE_AND_CONTINUE;
        }
        if ("return_to_gate".equals(normalized)) {
            return RETURN_TO_GATE;
        }
        throw new ValidationException("completion_mode must be one of: approve_and_continue, return_to_gate");
    }
}
