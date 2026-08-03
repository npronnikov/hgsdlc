package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class PublishModeAvailabilityService {

    private final ProjectRepository projectRepository;
    private final ScmProviderUsageService scmProviderUsageService;

    public PublishModeAvailabilityService(
            ProjectRepository projectRepository,
            ScmProviderUsageService scmProviderUsageService
    ) {
        this.projectRepository = projectRepository;
        this.scmProviderUsageService = scmProviderUsageService;
    }

    @Transactional(readOnly = true)
    public List<SettingsService.PublishModeOption> list(String contextRaw, UUID projectId) {
        String context = contextRaw == null ? "" : contextRaw.trim().toLowerCase(Locale.ROOT);
        if ("debug".equals(context)) {
            return List.of(option(RunPublishMode.LOCAL, true));
        }
        Project project = projectId == null ? null : projectRepository.findById(projectId).orElse(null);
        return List.of(
                option(RunPublishMode.BRANCH, true),
                option(RunPublishMode.DIRECT_PUSH, true),
                option(RunPublishMode.PR, scmProviderUsageService.isPrPublishingAvailable(project))
        );
    }

    private SettingsService.PublishModeOption option(RunPublishMode mode, boolean enabled) {
        return new SettingsService.PublishModeOption(mode.apiValue(), mode.label(), enabled);
    }
}
