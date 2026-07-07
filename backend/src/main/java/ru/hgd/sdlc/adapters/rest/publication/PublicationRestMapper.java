package ru.hgd.sdlc.adapters.rest.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.rest.catalog.rule.RuleResponse;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.publication.PublicationJob;
import ru.hgd.sdlc.domain.publication.PublicationRequest;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.util.List;

@Component
public class PublicationRestMapper {
    public List<PublicationController.PublicationRequestResponse> toRequestResponses(List<PublicationRequest> requests) {
        return requests.stream().map(PublicationController.PublicationRequestResponse::from).toList();
    }

    public List<PublicationController.PublicationJobResponse> toJobResponses(List<PublicationJob> jobs) {
        return jobs.stream().map(PublicationController.PublicationJobResponse::from).toList();
    }

    public SkillResponse toSkillResponse(SkillVersion skillVersion) {
        return SkillResponse.from(skillVersion);
    }

    public SubagentResponse toSubagentResponse(SubagentVersion subagentVersion) {
        return SubagentResponse.from(subagentVersion);
    }

    public RuleResponse toRuleResponse(RuleVersion ruleVersion) {
        return RuleResponse.from(ruleVersion);
    }

    public FlowResponse toFlowResponse(FlowVersion flowVersion, FlowYamlParser flowYamlParser) {
        return FlowResponse.from(flowVersion, flowYamlParser.parse(flowVersion.getFlowYaml()));
    }
}
