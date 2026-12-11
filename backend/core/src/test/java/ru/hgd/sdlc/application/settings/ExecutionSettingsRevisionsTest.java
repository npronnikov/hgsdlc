package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExecutionSettingsRevisionsTest {
    @Test
    void readsWorkerCapacityAndProfilesFromSharedPersistence() {
        var settings = mock(SettingsRepository.class);
        when(settings.findById(WorkerExecutionSettings.REVISION_KEY)).thenReturn(Optional.of(
                setting(WorkerExecutionSettings.REVISION_KEY, "3")));
        when(settings.findById(WorkerExecutionSettings.PROFILES_KEY)).thenReturn(Optional.of(
                setting(WorkerExecutionSettings.PROFILES_KEY, "{}")));
        when(settings.findAll()).thenReturn(List.of(setting("runtime.acp_max_live_processes", "3"),
                setting("runtime.assistant_max_sessions", "2"), setting("runtime.benchmark_max_sessions", "1")));

        var revisions = new ExecutionSettingsRevisions(settings);

        assertThat(revisions.readAfter(2)).contains(new ExecutionSettingsSnapshot(3,
                new AcpCapacityLimits(3, 2, 0), "{}"));
        assertThat(revisions.readAfter(3)).isEmpty();
    }

    private static SystemSetting setting(String key, String value) {
        return SystemSetting.builder().settingKey(key).settingValue(value).build();
    }
}
