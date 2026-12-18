package ru.hgd.sdlc.application.catalog.subagent.command;

import ru.hgd.sdlc.domain.auth.User;

public record RequestSubagentDeprecationCommand(String subagentId, User user) {
}
