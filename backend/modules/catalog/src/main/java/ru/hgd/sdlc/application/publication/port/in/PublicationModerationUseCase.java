package ru.hgd.sdlc.application.publication.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

public interface PublicationModerationUseCase {
    SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason);

    SkillVersion withdrawSkillPublication(String skillId, String version, User user);

    SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason);

    SubagentVersion withdrawSubagentPublication(String subagentId, String version, User user);

    FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason);

    FlowVersion withdrawFlowPublication(String flowId, String version, User user);
}
