package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;

import java.util.UUID;

/** Applies a callback inline for the historical local execution mode. */
public interface LegacyExternalGateCallbackResolution {
    void resolveCallback(UUID executionId, TerminalResult terminal, UUID terminalExchangeId);

    void technicalFailure(UUID executionId, String errorCode, String message);
}
