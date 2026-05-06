package ru.hgd.sdlc.application.execution;

import java.nio.file.Path;
import java.util.List;

public record AgentInvocationContext(
        Path workingDirectory,
        List<String> command,
        Path promptPath,
        Path rulePath,
        Path skillsRoot,
        Path stdoutPath,
        Path stderrPath,
        AgentPromptBuilder.AgentPromptPackage promptPackage
) {}
