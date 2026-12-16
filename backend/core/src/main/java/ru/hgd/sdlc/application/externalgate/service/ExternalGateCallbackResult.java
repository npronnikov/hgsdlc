package ru.hgd.sdlc.application.externalgate.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;

/** The normalized terminal result stored with its pinned exchange, before owner-side application. */
record ExternalGateCallbackResult(@JsonProperty("schema_version") int schemaVersion, TerminalResult terminal,
        @JsonProperty("error_code") String errorCode, @JsonProperty("error_message") String errorMessage,
        Source source) {
    static final int SCHEMA_VERSION = 1;

    enum Source { CALLBACK, POLL }

    ExternalGateCallbackResult {
        // Existing v1 records were written only by callback admission.
        if (source == null) source = Source.CALLBACK;
    }

    static ExternalGateCallbackResult terminal(TerminalResult terminal) {
        return new ExternalGateCallbackResult(SCHEMA_VERSION, terminal, null, null, Source.CALLBACK);
    }

    static ExternalGateCallbackResult polled(TerminalResult terminal) {
        return new ExternalGateCallbackResult(SCHEMA_VERSION, terminal, null, null, Source.POLL);
    }

    static ExternalGateCallbackResult technicalError(String code, String message) {
        return technicalError(code, message, Source.CALLBACK);
    }

    static ExternalGateCallbackResult technicalError(String code, String message, Source source) {
        return new ExternalGateCallbackResult(SCHEMA_VERSION, null, code,
                ExternalGateRedactor.cap(ExternalGateRedactor.redactBody(message), 4096), source);
    }

    boolean supported() {
        return schemaVersion == SCHEMA_VERSION && (terminal == null ? errorCode != null && !errorCode.isBlank()
                : terminal.outcome() != null && errorCode == null);
    }
}
