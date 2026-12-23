package ru.hgd.sdlc.application.settings.mcp;

import ru.hgd.sdlc.domain.shared.ValidationException;

final class McpValidationException extends ValidationException {
    private final String code;

    McpValidationException(String code) {
        this(code, code);
    }

    McpValidationException(String code, String message) {
        super(message);
        this.code = code;
    }

    String code() {
        return code;
    }
}
