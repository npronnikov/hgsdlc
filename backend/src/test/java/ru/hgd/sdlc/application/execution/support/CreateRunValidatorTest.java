package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

class CreateRunValidatorTest {

    @Test
    void runEntityGateModeFieldIsMapped() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .build();
        Assertions.assertEquals(RunGateMode.REQUIRE_ALL_GATES, run.getGateMode());
    }

    @Test
    void resolveGateModeDefaultsToRequireAll() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        Assertions.assertEquals(RunGateMode.REQUIRE_ALL_GATES, validator.resolveGateMode(null));
    }

    @Test
    void resolveGateModeParsesRequirePoOnly() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        Assertions.assertEquals(RunGateMode.REQUIRE_PO_GATES_ONLY, validator.resolveGateMode("require_po_gates_only"));
    }

    @Test
    void resolveGateModeRejectsUnknown() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        Assertions.assertThrows(ValidationException.class, () -> validator.resolveGateMode("invalid_mode"));
    }

    @Test
    void resolvePublishModeAcceptsDirectPush() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        Assertions.assertEquals(RunPublishMode.DIRECT_PUSH, validator.resolvePublishMode("direct_push"));
    }

    @Test
    void resolvePublishModeRejectsUnknownModeWithUpdatedMessage() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));
        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.resolvePublishMode("merge")
        );
        Assertions.assertEquals("publish_mode must be local, branch, direct_push or pr", ex.getMessage());
    }

    @Test
    void validateCreateRunAllowsMissingTargetBranch() {
        CreateRunValidator validator = new CreateRunValidator(Mockito.mock(SettingsService.class));

        Assertions.assertDoesNotThrow(() -> validator.validateCreateRunCommand(new CreateRunCommand(
                UUID.randomUUID(),
                null,
                "flow@1.0",
                "Implement feature",
                "run_console",
                "isolated_attempt_sessions",
                "local",
                null,
                null,
                false
        )));
    }

    @Test
    void validatePublishModeAvailabilityAllowsPrWhenEnabledBySettings() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.listAvailablePublishModes("run_launch")).thenReturn(List.of(
                new SettingsService.PublishModeOption("branch", "Branch", true),
                new SettingsService.PublishModeOption("pr", "PR", true)
        ));
        CreateRunValidator validator = new CreateRunValidator(settingsService);

        Assertions.assertDoesNotThrow(() -> validator.validatePublishModeAvailability(RunPublishMode.PR));
    }

    @Test
    void validatePublishModeAvailabilityRejectsPrWhenDisabledBySettings() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.listAvailablePublishModes("run_launch")).thenReturn(List.of(
                new SettingsService.PublishModeOption("branch", "Branch", true),
                new SettingsService.PublishModeOption("pr", "PR", false)
        ));
        CreateRunValidator validator = new CreateRunValidator(settingsService);

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> validator.validatePublishModeAvailability(RunPublishMode.PR)
        );
        Assertions.assertTrue(ex.getMessage().contains("Git Settings"));
    }
}
