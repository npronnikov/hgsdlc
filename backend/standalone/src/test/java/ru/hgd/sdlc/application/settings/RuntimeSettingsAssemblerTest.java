package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class RuntimeSettingsAssemblerTest {

    @Test
    void modelCatalogFingerprintIgnoresDefaultModelAndTracksLaunchConfiguration() {
        SettingsService.RuntimeSettings before = runtimeSettings("model-a", "codex-acp");
        SettingsService.RuntimeSettings defaultOnly = runtimeSettings("model-b", "codex-acp");
        SettingsService.RuntimeSettings changedCommand = runtimeSettings("model-b", "other-command");

        Assertions.assertEquals(
                RuntimeSettingsAssembler.ModelCatalogFingerprint.from(before),
                RuntimeSettingsAssembler.ModelCatalogFingerprint.from(defaultOnly)
        );
        Assertions.assertNotEquals(
                RuntimeSettingsAssembler.ModelCatalogFingerprint.from(before),
                RuntimeSettingsAssembler.ModelCatalogFingerprint.from(changedCommand)
        );
    }

    @Test
    void retentionPolicyUpdatesDoNotInvalidateTheModelCatalog() {
        var before = runtimeSettings("model-a", "codex-acp");
        Mockito.when(before.schedulerHistoryRetentionDays()).thenReturn(7);
        Mockito.when(before.assistantChatRetentionDays()).thenReturn(30);
        var after = runtimeSettings("model-a", "codex-acp");
        Mockito.when(after.schedulerHistoryRetentionDays()).thenReturn(45);
        Mockito.when(after.assistantChatRetentionDays()).thenReturn(0);

        Assertions.assertEquals(RuntimeSettingsAssembler.ModelCatalogFingerprint.from(before),
                RuntimeSettingsAssembler.ModelCatalogFingerprint.from(after));
    }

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
                () -> Assertions.assertEquals("No publication", ru.hgd.sdlc.domain.execution.RunPublishMode.LOCAL.label())
        );
    }

    private SettingsService.RuntimeSettings runtimeSettings(String defaultModel, String launchCommand) {
        SettingsService.RuntimeSettings settings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settings.codingAgent()).thenReturn("codex");
        Mockito.when(settings.defaultCodingModel()).thenReturn(defaultModel);
        Mockito.when(settings.agentLaunchCommand()).thenReturn(launchCommand);
        Mockito.when(settings.agentSettingsJson()).thenReturn("{}");
        Mockito.when(settings.agentSettingsJsonEnabled()).thenReturn(true);
        Mockito.when(settings.agentLoginShellEnabled()).thenReturn(true);
        return settings;
    }
}
