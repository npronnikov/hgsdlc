package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigJpaRepository;
import ru.hgd.sdlc.adapters.persistence.settings.ScmProviderConfigRepositoryImpl;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;

@Configuration(proxyBeanMethods = false)
public class ScmPersistenceConfiguration {
    @Bean
    ScmProviderConfigRepository scmProviderConfigRepository(ScmProviderConfigJpaRepository repository) {
        return new ScmProviderConfigRepositoryImpl(repository);
    }
}
