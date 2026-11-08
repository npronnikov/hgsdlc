package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.McpRefIssue;
import ru.hgd.sdlc.domain.auth.User;

import java.util.List;
import java.util.UUID;

public interface RunMcpPreflightUseCase {
    List<McpRefIssue> preflight(UUID projectId, String flowCanonicalName, boolean debugMode, User user);
}
