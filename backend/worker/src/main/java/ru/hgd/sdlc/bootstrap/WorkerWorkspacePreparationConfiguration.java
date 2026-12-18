package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.execution.OwnedWorkspaceRetentionStoreImpl;
import ru.hgd.sdlc.adapters.plugin.shared.OwnedRunWorkspaceRetentionArea;
import ru.hgd.sdlc.application.execution.OwnedRunWorkspaceTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunChangeRecorder;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkspaceCleanupLogRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspaceRetention;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.WorkspaceRetentionSettings;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.DiskSpacePort;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
@Import({OwnedRunWorkspaceTxService.class, RunUserFileService.class,
        WorkspaceFs.class, RunWorkspacePaths.class, RunRepositoryWorkspaceService.class, RunWorkspaceBootstrap.class,
        WorkerWorkspaceFilesystemConfiguration.class, WorkBranchService.class, GitOperationProperties.class,
        ProjectWorkspacePathResolver.class, CheckpointService.class, RunGitReviewCore.class})
public class WorkerWorkspacePreparationConfiguration {
    @Bean
    OwnedRunWorkspacePreparation ownedRunWorkspacePreparation(RunWorkerQueueRepository queue,
            ExecutionRunRepository runs, OwnedRunCreationRepository inputs, RunUserFilePreparation filePreparation,
            RunUserFileService files, RunWorkspacePaths paths, RunWorkspaceBootstrap bootstrap,
            OwnedRunWorkspaceTxService state, OwnedRunWorkspaceRetention retention) {
        return new OwnedRunWorkspacePreparation(queue, runs, inputs, filePreparation, files, paths, bootstrap, state,
                () -> retention.cleanup("prelaunch", true));
    }

    @Bean
    WorkspaceRetentionSettings workspaceRetentionSettings(WorkerSettingQueries repository, SettingsNormalizer normalizer) {
        return new WorkspaceRetentionSettings(repository, normalizer);
    }

    @Bean
    OwnedRunWorkspaceRetention ownedRunWorkspaceRetention(WorkerRegistrationSession registration,
            WorkerRegistryRepository registry, RunActivityRegistry activities, JdbcTemplate jdbc,
            WorkerProcessConfiguration.WorkerProcessResources resources, WorkspaceRetentionSettings settings,
            DiskSpacePort disks, ClockPort clock, RunWorkspaceCleanupLogRepository logs,
            PlatformTransactionManager transactions, RunChangeRecorder changes) {
        return new OwnedRunWorkspaceRetention(registration, registry, activities, new OwnedWorkspaceRetentionStoreImpl(jdbc, changes),
                new OwnedRunWorkspaceRetentionArea(resources.root(), resources.lease(), resources.processes()), settings,
                disks, clock, logs, transactions);
    }
}
