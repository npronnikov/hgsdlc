package ru.hgd.sdlc.bootstrap.worker;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkShutdownRepository;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.AgentWorkspaceSettings;
import ru.hgd.sdlc.application.settings.ExecutionSettingsRevisions;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.bootstrap.CoreRuntimeSupportConfiguration;
import ru.hgd.sdlc.bootstrap.ProcessExecutionConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration;
import ru.hgd.sdlc.bootstrap.WorkerSettingsConfiguration;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Import({
        CoreRuntimeSupportConfiguration.class,
        WorkerProcessConfiguration.class,
        WorkerSettingsConfiguration.class,
        WorkerHttpConfiguration.class,
        ProcessExecutionConfiguration.class,
        OwnedBenchmarkShutdownRepository.class,
        OwnedRunStopService.class,
        AuditTxService.class,
        WorkspaceFs.class,
        RunWorkspacePaths.class,
        RunRepositoryWorkspaceService.class,
        RunWorkspaceBootstrap.class,
        WorkBranchService.class,
        RepositoryRulesBootstrapSection.class,
        SettingsNormalizer.class,
        AgentTemplateLoader.class,
        AgentWorkspaceSettings.class,
        RunGitReviewCore.class,
        GitOperationProperties.class,
        ProjectWorkspacePathResolver.class,
        ProducedArtifactPaths.class
})
public class WorkerModuleConfiguration {
    @Bean
    ExecutionSettingsRevisions executionSettingsRevisions(SettingsRepository settings) {
        return new ExecutionSettingsRevisions(settings);
    }

    @Bean
    WorkspacePort workspacePort() {
        return new DefaultWorkspaceAdapter();
    }

    @Bean
    WorkspaceRootProvider workspaceRootProvider(WorkerRegistrationSession registration) {
        return registration::workspaceRoot;
    }
}
