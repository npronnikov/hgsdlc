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
        if (mode == null || sessionId == null || sessionId.isBlank()) {
            return baseCommand;
        }
        if (mode == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
            // Codex resume syntax: codex -a never exec resume <SESSION_ID> [flags] "<PROMPT>"
            // Insert "resume <sessionId>" after "exec " in the base command
            return baseCommand.replaceFirst(" exec ", " exec resume " + shellQuote(sessionId) + " ");
        }
        // NEW_SESSION: Codex assigns its own session ID, no flag needed
        return baseCommand;
    }
}
