package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class GigacodeCodingAgentStrategy extends CodingAgentPort {
    public GigacodeCodingAgentStrategy(
            RuleRepository ruleRepository,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        super(
                ruleRepository,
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
        return "gigacode";
    }
    @Override
    public String appendSessionCommand(String baseCommand, AgentSessionCommandMode mode, String sessionId) {
        if (mode == null || sessionId == null || sessionId.isBlank()) {
            return baseCommand;
        }
        if (mode == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
            return baseCommand + " --resume " + shellQuote(sessionId);
        }
        return baseCommand + " --session-id " + shellQuote(sessionId);
    }
}
