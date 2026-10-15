package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

/** The shared ACP workspace behavior, parameterized entirely by the YAML descriptor. */
public class ConfiguredCodingAgentStrategy extends CodingAgentPort {
    private final String id;
    private final AgentTemplateLoader agents;

    public ConfiguredCodingAgentStrategy(String id, AgentTemplateLoader agents,
            SkillRepository skillRepository, SubagentRepository subagentRepository,
            AuditTxService auditTxService, AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver, WorkspacePort workspacePort) {
        super(skillRepository, subagentRepository, auditTxService, agentPromptBuilder,
                catalogContentResolver, workspacePort);
        this.id = id;
        this.agents = agents;
    }

    @Override
    public String codingAgent() {
        return id;
    }

    @Override
    public String rulesFileName() {
        return agents.rulesFile(id);
    }

    @Override
    protected String subagentFileName(String subagentId) {
        return subagentId + agents.subagentFileExtension(id);
    }
}
