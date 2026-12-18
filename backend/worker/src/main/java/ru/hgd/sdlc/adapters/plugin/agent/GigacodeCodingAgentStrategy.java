package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class GigacodeCodingAgentStrategy extends CodingAgentPort {
    public GigacodeCodingAgentStrategy(
            SkillVersionQueries skillRepository,
            SubagentVersionQueries subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        super(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );
    }
    @Override
    public String codingAgent() {
        return "gigacode";
    }
}
