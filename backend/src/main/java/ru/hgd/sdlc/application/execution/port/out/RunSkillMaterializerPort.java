package ru.hgd.sdlc.application.execution.port.out;

import java.nio.file.Path;

// Execution-owned port; assistant-side adapter delegates to SkillMaterializerPort (severs execution -> assistant edge).
public interface RunSkillMaterializerPort {

    void materializeRunSkills(Path skillsDir);
}
