package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

class PublishModeAvailabilityServiceTest {

    @Test
    void runLaunchEnablesPrFromSelectedProjectProvider() {
        UUID projectId = UUID.randomUUID();
        Project project = new Project();
        project.setId(projectId);
        ProjectRepository projectRepository = Mockito.mock(ProjectRepository.class);
        ScmProviderUsageService usageService = Mockito.mock(ScmProviderUsageService.class);
        Mockito.when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
        Mockito.when(usageService.isPrPublishingAvailable(project)).thenReturn(true);

        PublishModeAvailabilityService service = new PublishModeAvailabilityService(projectRepository, usageService);

        List<SettingsService.PublishModeOption> options = service.list("run_launch", projectId);

        Assertions.assertEquals(List.of("branch", "direct_push", "pr", "local"),
                options.stream().map(SettingsService.PublishModeOption::code).toList());
        Assertions.assertTrue(options.stream().anyMatch(option -> "pr".equals(option.code()) && option.enabled()));
    }

    @Test
    void runLaunchDisablesPrWithoutSelectedProject() {
        PublishModeAvailabilityService service = new PublishModeAvailabilityService(
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderUsageService.class)
        );

        List<SettingsService.PublishModeOption> options = service.list("run_launch", null);

        Assertions.assertTrue(options.stream().anyMatch(option -> "pr".equals(option.code()) && !option.enabled()));
        Assertions.assertTrue(options.stream().anyMatch(option -> "local".equals(option.code()) && option.enabled()
                && "No publication".equals(option.label())));
        Assertions.assertEquals("branch", options.getFirst().code());
    }

    @Test
    void scheduleOffersNoPublicationAndKeepsBranchFirst() {
        PublishModeAvailabilityService service = new PublishModeAvailabilityService(
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderUsageService.class)
        );

        List<SettingsService.PublishModeOption> options = service.list("schedule", null);

        Assertions.assertEquals(List.of("branch", "direct_push", "pr", "local"),
                options.stream().map(SettingsService.PublishModeOption::code).toList());
        Assertions.assertTrue(options.getLast().enabled());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"unknown"})
    void otherContextsKeepExistingModes(String context) {
        PublishModeAvailabilityService service = new PublishModeAvailabilityService(
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderUsageService.class)
        );

        List<SettingsService.PublishModeOption> options = service.list(context, null);

        Assertions.assertEquals(List.of("branch", "direct_push", "pr"),
                options.stream().map(SettingsService.PublishModeOption::code).toList());
    }

    @Test
    void debugOnlyOffersBranchWithoutProject() {
        PublishModeAvailabilityService service = new PublishModeAvailabilityService(
                Mockito.mock(ProjectRepository.class),
                Mockito.mock(ScmProviderUsageService.class)
        );

        List<SettingsService.PublishModeOption> options = service.list("debug", null);

        Assertions.assertEquals(List.of("branch"),
                options.stream().map(SettingsService.PublishModeOption::code).toList());
        Assertions.assertTrue(options.getFirst().enabled());
    }
}
