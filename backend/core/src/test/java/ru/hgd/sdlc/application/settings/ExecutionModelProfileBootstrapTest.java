package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExecutionModelProfileBootstrapTest {
    private static final String MANIFEST = """
            {"schema_version":1,"profiles":{"default":{"profile_revision":"1","credential_scopes":[
            {"coding_agent":"qwen","credential_scope":"default","credential_scope_revision":"1"}]}}}
            """;
    private final SettingsRepository settings = mock(SettingsRepository.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ExecutionModelProfiles profiles = new ExecutionModelProfiles(settings, json, "default", "default");
    private final ExecutionModelProfileBootstrap bootstrap =
            new ExecutionModelProfileBootstrap(settings, profiles, json, () -> Instant.EPOCH);

    @Test
    void initializesManifestUnderRevisionLockAndAdvancesRevisionOnce() {
        var revision = SystemSetting.builder().settingKey(WorkerExecutionSettings.REVISION_KEY).settingValue("7").build();
        when(settings.lockById(WorkerExecutionSettings.REVISION_KEY)).thenReturn(Optional.of(revision));
        when(settings.existsById(ExecutionModelProfiles.SETTING_KEY)).thenReturn(false, true);

        bootstrap.initialize(MANIFEST);
        bootstrap.initialize(MANIFEST);

        var order = org.mockito.Mockito.inOrder(settings);
        order.verify(settings).lockById(WorkerExecutionSettings.REVISION_KEY);
        order.verify(settings).existsById(ExecutionModelProfiles.SETTING_KEY);
        order.verify(settings).save(org.mockito.ArgumentMatchers.argThat(setting ->
                ExecutionModelProfiles.SETTING_KEY.equals(setting.getSettingKey()) && MANIFEST.equals(setting.getSettingValue())));
        order.verify(settings).save(revision);
        order.verify(settings).lockById(WorkerExecutionSettings.REVISION_KEY);
        order.verify(settings).existsById(ExecutionModelProfiles.SETTING_KEY);
        order.verifyNoMoreInteractions();
        assertThat(revision.getSettingValue()).isEqualTo("8");
    }

    @Test
    void rejectsManifestWithoutCurrentCredentialScopeBeforeWriting() {
        var revision = SystemSetting.builder().settingKey(WorkerExecutionSettings.REVISION_KEY).settingValue("0").build();
        when(settings.lockById(anyString())).thenReturn(Optional.of(revision));

        assertThatThrownBy(() -> bootstrap.initialize(MANIFEST.replace("\"credential_scope\":\"default\"", "\"credential_scope\":\"other\"")))
                .isInstanceOf(IllegalStateException.class);
        verify(settings, never()).save(any());
    }
}
