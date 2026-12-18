package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.project.ProjectCommitSettingsService;

@Configuration(proxyBeanMethods = false)
@Import({GateApproveCommitService.class, GateCommitIdentityResolver.class, ProjectCommitSettingsService.class,
        UserAccountPolicy.class, RunGitIdentityConfiguration.class})
public class WorkerGateApprovalCommitConfiguration {
}
