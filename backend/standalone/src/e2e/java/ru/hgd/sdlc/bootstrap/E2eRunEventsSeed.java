package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.rest.events.RunStreamAccess;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.time.Instant;

@Component
@Profile("e2e")
public class E2eRunEventsSeed implements ApplicationRunner {
    private final SettingsRepository settings;
    private final boolean enabled;

    public E2eRunEventsSeed(SettingsRepository settings,
                            @Value("${HGSDLC_E2E_RUN_EVENTS:true}") boolean enabled) {
        this.settings = settings;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        settings.save(SystemSetting.builder()
                .settingKey(RunStreamAccess.ENABLED_KEY)
                .settingValue(Boolean.toString(enabled))
                .updatedAt(Instant.now())
                .updatedBy("e2e-seed")
                .build());
    }
}
