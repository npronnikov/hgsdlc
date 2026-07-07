package ru.hgd.sdlc.application.publication.port.in;

import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

public interface PublicationCommandUseCase {
    SkillVersion approveSkillPublication(String skillId, String version, User approver);

    SkillVersion rejectSkillPublication(String skillId, String version, User approver, String reason);

    SkillVersion retrySkillPublication(String skillId, String version, User user);

    SubagentVersion approveSubagentPublication(String subagentId, String version, User approver);

    SubagentVersion rejectSubagentPublication(String subagentId, String version, User approver, String reason);

    SubagentVersion retrySubagentPublication(String subagentId, String version, User user);

    RuleVersion approveRulePublication(String ruleId, String version, User approver);

    RuleVersion rejectRulePublication(String ruleId, String version, User approver, String reason);

    RuleVersion retryRulePublication(String ruleId, String version, User user);

    FlowVersion approveFlowPublication(String flowId, String version, User approver);

    FlowVersion rejectFlowPublication(String flowId, String version, User approver, String reason);

    FlowVersion retryFlowPublication(String flowId, String version, User user);
}
