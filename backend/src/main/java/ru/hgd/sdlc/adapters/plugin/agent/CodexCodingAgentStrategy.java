package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class CodexCodingAgentStrategy extends CodingAgentPort {
    public CodexCodingAgentStrategy(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        super(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }

    @Override
    public String codingAgent() {
        return "codex";
    }

    @Override
    public String rulesFileName() {
        // Codex CLI reads AGENTS.md; it never looks at CODEX.md.
        return "AGENTS.md";
    }
}
