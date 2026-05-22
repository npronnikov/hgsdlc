package ru.hgd.sdlc.application.catalog.subagent.command;

import ru.hgd.sdlc.domain.auth.User;

public record ApproveSubagentPublicationCommand(String subagentId, String version, User user) {
}
