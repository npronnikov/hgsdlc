package ru.hgd.sdlc.application.catalog.workflow.command;

import ru.hgd.sdlc.domain.auth.User;

public record RequestFlowDeprecationCommand(
        String flowId,
        User user
) {
}
