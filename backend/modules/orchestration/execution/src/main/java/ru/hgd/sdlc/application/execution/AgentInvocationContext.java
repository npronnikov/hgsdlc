package ru.hgd.sdlc.application.execution;

import java.nio.file.Path;

public record AgentInvocationContext(
        Path workingDirectory,
        Path promptPath,
        Path skillsRoot,
        Path stdoutPath,
        Path stderrPath,
        AgentPromptBuilder.AgentPromptPackage promptPackage
) {
}
