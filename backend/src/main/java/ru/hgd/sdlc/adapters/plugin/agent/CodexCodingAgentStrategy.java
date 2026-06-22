package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class CodexCodingAgentStrategy extends CodingAgentPort {
    public CodexCodingAgentStrategy(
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
        return "codex";
    }

    @Override
    public String appendSessionCommand(String baseCommand, AgentSessionCommandMode mode, String sessionId) {
        if (mode == null || mode == AgentSessionCommandMode.NEW_SESSION) {
            return baseCommand;
        }
        if (mode == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
            String resumeTarget = sessionId == null || sessionId.isBlank()
                    // Temporary fallback until runtime persists the real Codex thread_id.
                    ? "--last"
                    : shellQuote(sessionId);
            return baseCommand.replaceFirst(" exec ", " exec resume " + resumeTarget + " ");
        }
        return baseCommand;
    }
}
