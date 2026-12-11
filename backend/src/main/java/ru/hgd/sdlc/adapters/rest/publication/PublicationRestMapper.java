package ru.hgd.sdlc.adapters.rest.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.rest.catalog.skill.SkillResponse;
import ru.hgd.sdlc.adapters.rest.catalog.subagent.SubagentResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowResponse;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;


@Component
public class PublicationRestMapper {
    public SkillResponse toSkillResponse(SkillVersion skillVersion) {
        return SkillResponse.from(skillVersion);
    }

    public SubagentResponse toSubagentResponse(SubagentVersion subagentVersion) {
        return SubagentResponse.from(subagentVersion);
    }

    public FlowResponse toFlowResponse(FlowVersion flowVersion, FlowYamlParser flowYamlParser) {
        return FlowResponse.from(flowVersion, flowYamlParser.parse(flowVersion.getFlowYaml()));
    }
}
