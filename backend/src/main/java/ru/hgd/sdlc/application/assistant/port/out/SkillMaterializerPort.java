package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.AssistantScreen;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

public interface SkillMaterializerPort {

    /** Write {@code <stem>/SKILL.md} per non-underscore skill; admin-only stems NOT included. */
    void materializeInto(Path skillsDir);

    /**
     * Write only the admin-only stems (app-logs). Вызывается per-turn под гейтом
     * canViewAppLogs — материализация при создании сессии невозможна: респавн из
     * ask-пути не знает прав пользователя.
     */
    void materializeAdminSkillsInto(Path skillsDir);

    void materializeRunSkills(Path skillsDir);

    Optional<String> globalGuidance();

    /** Screen-hint stems, admin-only stems dropped unless {@code includeAdminOnly}. */
    List<String> stemsForScreen(AssistantScreen screen, boolean includeAdminOnly);
}
