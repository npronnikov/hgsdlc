package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

class RuntimeSettingsAssemblerTest {

    @Test
    void runPublishModeEnumExposesCodeAndLabel() {
        Assertions.assertAll(
                () -> Assertions.assertEquals("branch", ru.hgd.sdlc.domain.execution.RunPublishMode.BRANCH.apiValue()),
                () -> Assertions.assertEquals("Branch", ru.hgd.sdlc.domain.execution.RunPublishMode.BRANCH.label()),
                () -> Assertions.assertEquals("direct_push", ru.hgd.sdlc.domain.execution.RunPublishMode.DIRECT_PUSH.apiValue()),
                () -> Assertions.assertEquals("Direct push", ru.hgd.sdlc.domain.execution.RunPublishMode.DIRECT_PUSH.label()),
                () -> Assertions.assertEquals("pr", ru.hgd.sdlc.domain.execution.RunPublishMode.PR.apiValue()),
                () -> Assertions.assertEquals("PR", ru.hgd.sdlc.domain.execution.RunPublishMode.PR.label()),
                () -> Assertions.assertEquals("local", ru.hgd.sdlc.domain.execution.RunPublishMode.LOCAL.apiValue()),
                () -> Assertions.assertEquals("Local", ru.hgd.sdlc.domain.execution.RunPublishMode.LOCAL.label())
        );
    }
}
