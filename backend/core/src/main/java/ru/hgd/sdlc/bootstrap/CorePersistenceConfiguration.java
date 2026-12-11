package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import ru.hgd.sdlc.adapters.persistence.auth.ApiKeyJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.ApiKeyRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.AuthSessionJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.AuthSessionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.IdentityLinkJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.IdentityLinkRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.auth.UserJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.UserRepositoryImpl;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;

@Configuration(proxyBeanMethods = false)
@EntityScan(basePackages = "ru.hgd.sdlc.domain")
@EnableJpaRepositories(basePackages = "ru.hgd.sdlc.adapters.persistence")
@Import(WorkerSchemaRuntimeConfiguration.class)
public class CorePersistenceConfiguration {
    @Bean
    public AuthSessionRepository authSessionRepository(AuthSessionJpaRepository authSessionRepository) {
        return new AuthSessionRepositoryImpl(authSessionRepository);
    }

    @Bean
    public UserRepository userRepository(UserJpaRepository userRepository) {
        return new UserRepositoryImpl(userRepository);
    }

    @Bean
    public IdentityLinkRepository identityLinkRepository(IdentityLinkJpaRepository identityLinkJpaRepository) {
        return new IdentityLinkRepositoryImpl(identityLinkJpaRepository);
    }

    @Bean
    public AuthBootstrapStateRepository authBootstrapStateRepository(AuthBootstrapStateJpaRepository repository) {
        return new AuthBootstrapStateRepositoryImpl(repository);
    }

    @Bean
    public ApiKeyRepository apiKeyRepository(ApiKeyJpaRepository apiKeyJpaRepository) {
        return new ApiKeyRepositoryImpl(apiKeyJpaRepository);
    }
}
