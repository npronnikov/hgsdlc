package ru.hgd.sdlc.application.execution.acp;

import ru.hgd.sdlc.domain.execution.RunLaunchSource;

import java.util.UUID;

/** Detached launch facts used by the local ACP process adapter. */
public record AcpRunLaunch(UUID id, String workspaceRoot, RunLaunchSource launchSource, boolean hasResolvedModels) {
}
