package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import ru.hgd.sdlc.adapters.plugin.agent.ClaudeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.StubClaudeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.CodexCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.GigacodeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.QwenCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.executor.*;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultIdentityAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.SystemClockAdapter;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

@Configuration
public class PluginAdaptersConfig {
    @Bean
    public ClockPort clockPort() {
        return new SystemClockAdapter();
    }

    @Bean
    public IdentityPort identityPort() {
        return new DefaultIdentityAdapter();
    }

    @Bean
    public WorkspacePort workspacePort() {
        return new DefaultWorkspaceAdapter();
    }

    @Bean
    public ProcessExecutionPort processExecutionPort(ExecutionRunRepository executionRunRepository) {
        return new DefaultProcessExecutionAdapter(executionRunRepository);
    }

    @Bean
    public NodeExecutorPort aiNodeExecutor() {
        return new AiNodeExecutor();
    }

    @Bean
    public NodeExecutorPort commandNodeExecutor() {
        return new CommandNodeExecutor();
    }

    @Bean
    public NodeExecutorPort terminalNodeExecutor() {
        return new TerminalNodeExecutor();
    }

    @Bean
    public NodeExecutorPort humanInputNodeExecutor() {
        return new HumanInputNodeExecutor();
    }

    @Bean
    public NodeExecutorPort humanApprovalNodeExecutor() {
        return new HumanApprovalNodeExecutor();
    }

    @Bean
    @Profile("!e2e")
    public CodingAgentPort claudeCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        return new ClaudeCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }

    @Bean
    @Profile("e2e")
    public CodingAgentPort stubClaudeCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        return new StubClaudeCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }

    @Bean
    public CodingAgentPort qwenCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        return new QwenCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }

    @Bean
    public CodingAgentPort codexCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        return new CodexCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }

    @Bean
    public CodingAgentPort gigacodeCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            SettingsService settingsService
    ) {
        return new GigacodeCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort,
                settingsService
        );
    }
}
