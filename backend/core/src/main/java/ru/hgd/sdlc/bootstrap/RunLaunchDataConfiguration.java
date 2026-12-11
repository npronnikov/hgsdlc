package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.catalog.workflow.WorkflowJpaRepository;
import ru.hgd.sdlc.adapters.persistence.catalog.workflow.WorkflowRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefJpaRepository;
import ru.hgd.sdlc.adapters.persistence.project.ProjectRepositoryRefRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.mcp.McpServerSettingsRepositoryImpl;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshotService;
import ru.hgd.sdlc.application.execution.mcp.McpSettingsResolver;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.FlowSnapshotPathNormalizer;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.application.execution.support.RunRepositorySelectionService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.settings.mcp.McpServerSettingsRepository;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;

@Configuration(proxyBeanMethods = false)
@Import({FlowYamlParser.class, JsonSchemaValidator.class, McpRunSnapshotService.class, McpSettingsResolver.class,
        AiInstructionEnvVarScanner.class, CreateRunValidator.class, FlowSnapshotPathNormalizer.class,
        MultirepoFlowPathService.class, RunRepositorySelectionService.class, ScmGitAuthService.class,
        ScmProviderUsageService.class, ScmReadConfiguration.class})
class RunLaunchDataConfiguration {
    @Bean
    public McpServerSettingsRepository mcpServerSettingsRepository(
            McpServerSettingsJpaRepository mcpServerSettingsRepository
    ) {
        return new McpServerSettingsRepositoryImpl(mcpServerSettingsRepository);
    }

    @Bean
    public ProjectRepositoryRefRepository projectRepositoryRefRepository(
            ProjectRepositoryRefJpaRepository projectRepository
    ) {
        return new ProjectRepositoryRefRepositoryImpl(projectRepository);
    }

    @Bean
    public WorkflowRepository workflowRepository(WorkflowJpaRepository workflowRepository) {
        return new WorkflowRepositoryImpl(workflowRepository);
    }
}
