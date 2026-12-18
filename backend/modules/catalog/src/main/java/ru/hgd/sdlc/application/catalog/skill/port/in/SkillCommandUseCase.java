package ru.hgd.sdlc.application.catalog.skill.port.in;

import ru.hgd.sdlc.application.catalog.skill.command.*;
import ru.hgd.sdlc.application.catalog.skill.result.SkillResult;

public interface SkillCommandUseCase {
    SkillResult save(SaveSkillCommand command);

    SkillResult requestDeprecation(RequestSkillDeprecationCommand command);

    SkillResult approvePublication(ApproveSkillPublicationCommand command);

    SkillResult rejectPublication(RejectSkillPublicationCommand command);

    void deleteDraft(DeleteSkillDraftCommand command);
}
