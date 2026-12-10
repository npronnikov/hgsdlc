package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;

/** The normalized terminal result stored with its pinned exchange, before owner-side application. */
record ExternalGateCallbackResult(@JsonProperty("schema_version") int schemaVersion, TerminalResult terminal,
        @JsonProperty("error_code") String errorCode, @JsonProperty("error_message") String errorMessage,
        Source source) {
    enum Source { CALLBACK, POLL }

    ExternalGateCallbackResult {
        // Existing v1 records were written only by callback admission.
        if (source == null) source = Source.CALLBACK;
    }

    static ExternalGateCallbackResult terminal(TerminalResult terminal) {
        return new ExternalGateCallbackResult(1, terminal, null, null, Source.CALLBACK);
    }

    static ExternalGateCallbackResult polled(TerminalResult terminal) {
        return new ExternalGateCallbackResult(1, terminal, null, null, Source.POLL);
    }

    static ExternalGateCallbackResult technicalError(String code, String message) {
        return new ExternalGateCallbackResult(1, null, code,
                ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(message), 4096), Source.CALLBACK);
    }

    boolean supported() {
        return schemaVersion == 1 && (terminal == null ? errorCode != null && !errorCode.isBlank()
                : terminal.outcome() != null && errorCode == null);
    }
}
