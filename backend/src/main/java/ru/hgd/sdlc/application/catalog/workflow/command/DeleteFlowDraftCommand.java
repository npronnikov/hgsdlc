package ru.hgd.sdlc.application.catalog.workflow.command;

import ru.hgd.sdlc.domain.auth.User;

public record DeleteFlowDraftCommand(
        String flowId,
        String version,
        User user
) {
}
