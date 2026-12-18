package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.domain.auth.AuthSession;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class AuthSessionRepositoryImpl implements AuthSessionRepository {
    private final AuthSessionJpaRepository repository;
    private final UserJpaRepository users;
    public AuthSessionRepositoryImpl(AuthSessionJpaRepository repository, UserJpaRepository users) {
        this.repository = repository;
        this.users = users;
    }
    @Override
    public AuthSession save(AuthSession session) {
        var user = users.findById(session.getUser().getId()).orElseThrow();
        return repository.save(AuthSessionPersistenceEntity.fromDomain(session, user)).toDomain();
    }
    @Override
    public Optional<AuthSession> findByToken(String token) {
        return repository.findByToken(token).map(AuthSessionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<AuthSession> findByTokenWithUser(String token) {
        return repository.findByTokenWithUser(token).map(AuthSessionPersistenceEntity::toDomain);
    }
    @Override
    public void delete(AuthSession session) {
        repository.deleteById(session.getId());
    }
    @Override
    public void deleteByUserId(UUID userId) {
        repository.deleteByUserId(userId);
    }
    @Override
    public void deleteByExpiresAtBefore(Instant now) {
        repository.deleteByExpiresAtBefore(now);
    }
}
