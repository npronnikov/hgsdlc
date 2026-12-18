package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.plugin.agent.ClaudeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.CodexCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.GigacodeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.OpenCodeCodingAgentStrategy;
import ru.hgd.sdlc.adapters.plugin.agent.QwenCodingAgentStrategy;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;

@Configuration(proxyBeanMethods = false)
public class CodingAgentStrategyConfiguration {
    @Bean
    public CodingAgentPort claudeCodingAgentPort(
            SkillVersionQueries skillRepository,
            SubagentVersionQueries subagentRepository,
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
            SkillVersionQueries skillRepository,
            SubagentVersionQueries subagentRepository,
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
            SkillVersionQueries skillRepository,
            SubagentVersionQueries subagentRepository,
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
            SkillVersionQueries skillRepository,
            SubagentVersionQueries subagentRepository,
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
            SkillVersionQueries skillRepository,
            SubagentVersionQueries subagentRepository,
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
