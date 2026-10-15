package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.agent.ConfiguredCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.executor.*;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultDiskSpaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultIdentityAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultSystemMetricsAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.SystemClockAdapter;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.SystemMetricsPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

import java.util.List;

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
    public List<CodingAgentPort> codingAgentStrategies(
            AgentTemplateLoader agents,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            AuditTxService auditTxService,
            AgentPromptBuilder agentPromptBuilder,
            CatalogContentResolver catalogContentResolver,
            WorkspacePort workspacePort,
            RunSkillMaterializerPort runSkillMaterializer
    ) {
        return agents.supportedAgents().stream().map(id -> {
            CodingAgentPort strategy = new ConfiguredCodingAgentStrategy(
                    id, agents, skillRepository, subagentRepository, auditTxService,
                    agentPromptBuilder, catalogContentResolver, workspacePort);
            strategy.setRunSkillMaterializer(runSkillMaterializer);
            return strategy;
        }).toList();
    }
}
