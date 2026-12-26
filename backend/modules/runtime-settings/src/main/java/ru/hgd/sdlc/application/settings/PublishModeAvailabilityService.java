package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.project.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PublishModeAvailabilityService {
    private final ProjectQueries projectRepository;
    private final ScmProviderUsageService scmProviderUsageService;

    @Transactional(readOnly = true)
    public List<SettingsService.PublishModeOption> list(String contextRaw, UUID projectId) {
        String context = contextRaw == null ? "" : contextRaw.trim().toLowerCase(Locale.ROOT);
        if ("debug".equals(context)) {
            return List.of(option(RunPublishMode.BRANCH, true));
        }
        Project project = projectId == null ? null : projectRepository.findById(projectId).orElse(null);
        List<SettingsService.PublishModeOption> options = new ArrayList<>(List.of(
                option(RunPublishMode.BRANCH, true),
                option(RunPublishMode.DIRECT_PUSH, true),
                option(RunPublishMode.PR, scmProviderUsageService.isPrPublishingAvailable(project))
        ));
        if ("run_launch".equals(context) || "schedule".equals(context)) {
            options.add(option(RunPublishMode.LOCAL, true));
        }
        return List.copyOf(options);
    }

    private SettingsService.PublishModeOption option(RunPublishMode mode, boolean enabled) {
        return new SettingsService.PublishModeOption(mode.apiValue(), mode.label(), enabled);
    }
}
