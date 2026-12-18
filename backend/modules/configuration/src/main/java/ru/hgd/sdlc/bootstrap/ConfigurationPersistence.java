package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.persistence.settings.SettingsJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.SettingsRepositoryImpl;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

@Configuration(proxyBeanMethods = false)
public class ConfigurationPersistence {
    @Bean
    SettingsRepository settingsRepository(SettingsJpaRepository repository) {
        return new SettingsRepositoryImpl(repository);
    }
}
