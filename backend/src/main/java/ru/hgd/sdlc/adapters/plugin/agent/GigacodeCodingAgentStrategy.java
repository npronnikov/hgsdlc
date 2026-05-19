package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class GigacodeCodingAgentStrategy extends CodingAgentPort {
    public GigacodeCodingAgentStrategy(
            RuleRepository ruleRepository,
            SkillRepository skillRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService,
            AgentWorkspaceQuarantineService agentWorkspaceQuarantineService
    ) {
        super(
                ruleRepository,
                skillRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService,
                agentWorkspaceQuarantineService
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
