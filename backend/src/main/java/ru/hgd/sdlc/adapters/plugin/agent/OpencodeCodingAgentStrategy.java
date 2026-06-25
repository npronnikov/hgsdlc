package ru.hgd.sdlc.adapters.plugin.agent;

import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

public class OpencodeCodingAgentStrategy extends CodingAgentPort {
    public OpencodeCodingAgentStrategy(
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
        return "opencode";
    }

    @Override
    public String appendSessionCommand(String baseCommand, AgentSessionCommandMode mode, String sessionId) {
        // Флаги сверены с opencode CLI 1.17.9: `-s, --session <id>` продолжает сессию,
        // `-c, --continue` — последнюю. Новая сессия создаётся автоматически без флага.
        if (mode == AgentSessionCommandMode.RESUME_PREVIOUS_SESSION) {
            if (sessionId == null || sessionId.isBlank()) {
                return baseCommand + " --continue";
            }
            return baseCommand + " --session " + shellQuote(sessionId);
        }
        return baseCommand;
    }
}
