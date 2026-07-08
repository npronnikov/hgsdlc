package ru.hgd.sdlc.application.catalog.subagent.command;

import ru.hgd.sdlc.domain.auth.User;

public record DeleteSubagentDraftCommand(String subagentId, String version, User user) {
}
