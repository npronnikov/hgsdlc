package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;

import java.util.Optional;

@Transactional
public class AuthBootstrapStateRepositoryImpl implements AuthBootstrapStateRepository {
    private final AuthBootstrapStateJpaRepository repository;

    public AuthBootstrapStateRepositoryImpl(AuthBootstrapStateJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<AuthBootstrapState> lockSingleton() {
        return repository.findSingletonForUpdate();
    }

    @Override
    public AuthBootstrapState save(AuthBootstrapState state) {
        return repository.save(state);
    }
}
