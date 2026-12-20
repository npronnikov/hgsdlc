package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.OwnedRunWorkspaceTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunWorkspacePreparation;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkBranchService;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;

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
            OwnedRunWorkspaceTxService state) {
        return new OwnedRunWorkspacePreparation(queue, runs, inputs, filePreparation, files, paths, bootstrap, state);
    }
}
