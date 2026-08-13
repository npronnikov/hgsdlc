package ru.hgd.sdlc.adapters.plugin.assistant;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.execution.port.out.RunSkillMaterializerPort;

import java.nio.file.Path;

// Breaks the execution-assistant dependency cycle: execution depends only on its own RunSkillMaterializerPort.
@Component
@RequiredArgsConstructor
public class RunSkillMaterializerAdapter implements RunSkillMaterializerPort {

    private final SkillMaterializerPort delegate;

    @Override
    public void materializeRunSkills(Path skillsDir) {
        delegate.materializeRunSkills(skillsDir);
    }
}
