package ru.hgd.sdlc.bootstrap.identity;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.auth.WorkerSessionAuthenticator;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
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
import ru.hgd.sdlc.adapters.persistence.team.TeamJpaRepository;
import ru.hgd.sdlc.adapters.persistence.team.TeamRepositoryImpl;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;

/** Identity owns its repository adapters; the application composition shares the existing persistence unit. */
@Configuration(proxyBeanMethods = false)
public class IdentityPersistenceConfiguration {
    @Bean
    public WorkerSessionQuery workerSessionQuery(JdbcTemplate jdbc, UserIdentityQueries users) {
        return new WorkerSessionAuthenticator(jdbc, users);
    }

    @Bean
    public AuthSessionRepository authSessionRepository(AuthSessionJpaRepository authSessionRepository, UserJpaRepository users) {
        return new AuthSessionRepositoryImpl(authSessionRepository, users);
    }

    @Bean
    public UserRepository userRepository(UserJpaRepository userRepository, JdbcTemplate jdbc, ApplicationEventPublisher events) {
        return new UserRepositoryImpl(userRepository, jdbc, events);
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

    @Bean
    public TeamRepository teamRepository(TeamJpaRepository teamRepository, ApplicationEventPublisher events) {
        return new TeamRepositoryImpl(teamRepository, events);
    }
}
