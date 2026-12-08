package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.agent.ClaudeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.CodexCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.GigacodeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.OpenCodeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.QwenCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.executor.*;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultDiskSpaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultIdentityAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultSystemMetricsAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.adapters.plugin.shared.SystemClockAdapter;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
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
    public DiskSpacePort diskSpacePort() {
        return new DefaultDiskSpaceAdapter();
    }

    @Bean
    public SystemMetricsPort systemMetricsPort() {
        return new DefaultSystemMetricsAdapter();
    }

    @Bean
    public ProcessExecutionPort processExecutionPort(ExecutionRunRepository executionRunRepository,
            ObjectProvider<WorkerRunProcesses> workerProcesses) {
        return new DefaultProcessExecutionAdapter(executionRunRepository, workerProcesses.getIfAvailable());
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
    public CodingAgentPort claudeCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        return new ClaudeCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );
    }

    @Bean
    public CodingAgentPort qwenCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        return new QwenCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );
    }

    @Bean
    public CodingAgentPort codexCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        return new CodexCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );
    }

    @Bean
    public CodingAgentPort gigacodeCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        return new GigacodeCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );
    }

    @Bean
    public CodingAgentPort openCodeCodingAgentPort(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort
    ) {
        return new OpenCodeCodingAgentStrategy(
                skillRepository,
                subagentRepository,
                auditTxService,
                agentPromptBuilder,
                catalogContentResolver,
                workspacePort
        );
    }
}
