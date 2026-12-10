package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;

/** Durable, versioned data needed by the owner after accepting an authenticated callback. */
record ExternalGateCallbackResult(@JsonProperty("schema_version") int schemaVersion, TerminalResult terminal,
        @JsonProperty("error_code") String errorCode, @JsonProperty("error_message") String errorMessage) {
    static ExternalGateCallbackResult terminal(TerminalResult terminal) {
        return new ExternalGateCallbackResult(1, terminal, null, null);
    }

    static ExternalGateCallbackResult technicalError(String code, String message) {
        return new ExternalGateCallbackResult(1, null, code,
                ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(message), 4096));
    }

    boolean supported() {
        return schemaVersion == 1 && (terminal == null ? errorCode != null && !errorCode.isBlank()
                : terminal.outcome() != null && errorCode == null);
    }
}
