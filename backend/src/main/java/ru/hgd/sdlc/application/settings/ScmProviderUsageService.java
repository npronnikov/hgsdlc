package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;

@Service
public class ScmProviderUsageService {
    private final ScmProviderConfigService scmProviderConfigService;
    private final ScmGitAuthService scmGitAuthService;

    public ScmProviderUsageService(
            ScmProviderConfigService scmProviderConfigService,
            ScmGitAuthService scmGitAuthService
    ) {
        this.scmProviderConfigService = scmProviderConfigService;
        this.scmGitAuthService = scmGitAuthService;
    }

    public ScmProviderConfig validateProjectRun(
            Project project,
            List<ProjectRepositoryEntity> repositories,
            RunPublishMode publishMode
    ) {
        if (project == null || project.getScmProviderId() == null) {
            throw new ValidationException("SCM provider must be selected for project before launching a run");
        }
        ScmProviderConfig provider = scmProviderConfigService.getRequired(project.getScmProviderId());
        if (repositories != null) {
            for (ProjectRepositoryEntity repository : repositories) {
                scmGitAuthService.validateGitCredentials(repository.getRepoUrl(), provider);
            }
        }
        if (publishMode == RunPublishMode.PR) {
            String apiBaseUrl = TextUtil.trimToNull(provider.getApiBaseUrl());
            String token = TextUtil.trimToNull(provider.getApiToken());
            if (apiBaseUrl == null || token == null) {
                throw new ValidationException("API base URL and API token are required for PR publishing");
            }
        }
        return provider;
    }
}
