package ru.hgd.sdlc.application.publication.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

public interface PublicationCommandUseCase {
    SkillVersion approveSkillPublication(String skillId, String version, User approver);

    SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason);

    /**
     * Отзыв заявки автором: PENDING_APPROVAL → DRAFT, черновик снова редактируем.
     * В отличие от reject, доступен подавшему заявку, а не только аппруверу.
     */
    SkillVersion withdrawSkillPublication(String skillId, String version, User user);

    SkillVersion retrySkillPublication(String skillId, String version, User user);

    SubagentVersion approveSubagentPublication(String subagentId, String version, User approver);

    SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason);

    SubagentVersion withdrawSubagentPublication(String subagentId, String version, User user);

    SubagentVersion retrySubagentPublication(String subagentId, String version, User user);
    FlowVersion approveFlowPublication(String flowId, String version, User approver);

    FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason);

    FlowVersion withdrawFlowPublication(String flowId, String version, User user);

    FlowVersion retryFlowPublication(String flowId, String version, User user);
}
