package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.settings.SystemSetting;

public class ExecutionModelProfileBootstrap {
    private final SettingsRepository settings;
    private final ExecutionModelProfiles profiles;
    private final ObjectMapper json;
    private final ClockPort clock;

    public ExecutionModelProfileBootstrap(SettingsRepository settings, ExecutionModelProfiles profiles,
            ObjectMapper json, ClockPort clock) {
        this.settings = settings;
        this.profiles = profiles;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public void initialize(String manifest) {
        if (manifest.isBlank()) {
            return;
        }

        // All API replicas serialize first initialization on the existing execution revision row.
        var revision = settings.lockById(WorkerExecutionSettings.REVISION_KEY)
                .orElseThrow(() -> new IllegalStateException("Execution settings revision is unavailable"));
        if (settings.existsById(ExecutionModelProfiles.SETTING_KEY)) {
            return;
        }
        try {
            profiles.validateBootstrapManifest(json.readTree(manifest));
        } catch (JsonProcessingException | RuntimeException invalid) {
            throw new IllegalStateException("Invalid bootstrap manifest for the configured model profile and scope");
        }
        long next = Math.incrementExact(WorkerExecutionSettings.requireValidRevision(revision));
        var now = clock.now();
        settings.save(SystemSetting.builder().settingKey(ExecutionModelProfiles.SETTING_KEY)
                .settingValue(manifest).updatedAt(now).updatedBy("system").build());
        revision.setSettingValue(Long.toString(next));
        revision.setUpdatedAt(now);
        revision.setUpdatedBy("system");
        settings.save(revision);
    }
}
