package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

class CreateRunValidatorTest {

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
}
