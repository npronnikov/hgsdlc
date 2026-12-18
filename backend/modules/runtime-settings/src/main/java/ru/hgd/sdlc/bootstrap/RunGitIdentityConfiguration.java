package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.settings.SettingsNormalizer;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.settings.SystemSetting;

import java.util.stream.Collectors;

@Import(SettingsNormalizer.class)
public class RunGitIdentityConfiguration {
    @Bean
    RunGitIdentitySettings runGitIdentitySettings(WorkerSettingQueries settings, SettingsNormalizer normalizer) {
        return () -> {
            var values = settings.findAll().stream()
                    .collect(Collectors.toMap(SystemSetting::getSettingKey, SystemSetting::getSettingValue));
            return new RunGitIdentitySettings.Identity(
                    normalizer.normalizeLocalGitUsername(values.get(RunGitIdentitySettings.USERNAME_KEY)),
                    normalizer.normalizeLocalGitEmail(values.get(RunGitIdentitySettings.EMAIL_KEY)));
        };
    }
}
