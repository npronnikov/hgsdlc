package ru.hgd.sdlc.application.publication.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

public interface PublicationCommandUseCase extends ApproveFlowPublicationUseCase {
    SkillVersion approveSkillPublication(String skillId, String version, User approver);

    SkillVersion retrySkillPublication(String skillId, String version, User user);

    SubagentVersion approveSubagentPublication(String subagentId, String version, User approver);

    SubagentVersion retrySubagentPublication(String subagentId, String version, User user);

    FlowVersion retryFlowPublication(String flowId, String version, User user);

    void recoverPublication(java.util.UUID requestId, java.util.UUID jobId, String prUrl, boolean resumeCreatePr, User user);
}
