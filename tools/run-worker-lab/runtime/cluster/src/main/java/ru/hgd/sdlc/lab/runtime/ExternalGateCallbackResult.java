package ru.hgd.sdlc.lab.runtime;

import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;

public record ExternalGateCallbackResult(TerminalResult terminal, String errorCode, String errorMessage) {}
