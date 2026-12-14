package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunGitReviewRefs;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;

@Configuration(proxyBeanMethods = false)
@Import({GitReviewService.class, ActiveArtifactVersionResolver.class, GateDecisionPolicyService.class,
        RunScopeSnapshotService.class, ArtifactPathResolver.class, RunGitCommandRunner.class, ScmGitAuthService.class})
public class WorkerGateReviewConfiguration {
    @Bean
    RunGitReviewRefs runGitReviewRefs(RunGitCommandRunner commands, RunWorkspacePaths paths, ProjectRepository projects,
            ScmProviderConfigReader providers, ScmGitAuthService gitAuth) {
        return new RunGitReviewRefs(commands, paths, projects, providers::getRequired, gitAuth);
    }
}
