package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.AssistantScreen;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

public interface SkillMaterializerPort {

    void materializeInto(Path skillsDir);

    void materializeRunSkills(Path skillsDir);

    Optional<String> globalGuidance();

    List<String> stemsForScreen(AssistantScreen screen);
}
