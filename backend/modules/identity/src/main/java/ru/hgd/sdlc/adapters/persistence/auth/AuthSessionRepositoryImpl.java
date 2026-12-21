package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.domain.auth.AuthSession;

import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.List;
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
    public AuthSession save(AuthSession session, String rawToken) {
        var user = users.findById(session.getUser().getId()).orElseThrow();
        return repository.save(AuthSessionPersistenceEntity.fromDomain(session, user, SessionTokenHasher.hash(rawToken))).toDomain();
    }
    @Override
    public Optional<AuthSession> findByToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return repository.findByTokenHash(SessionTokenHasher.hash(token)).map(AuthSessionPersistenceEntity::toDomain);
    }
    @Override
    public Optional<AuthSession> findByTokenWithUser(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return repository.findByTokenHashWithUser(SessionTokenHasher.hash(token)).map(AuthSessionPersistenceEntity::toDomain);
    }
    @Override
    public void delete(AuthSession session) {
        repository.deleteById(session.getId());
    }
    @Override
    public long deleteByUserId(UUID userId) {
        return repository.deleteByUserId(userId);
    }
    @Override
    public int deleteExpired(Instant cutoff, int limit) {
        return repository.deleteExpired(cutoff, limit);
    }
    @Override
    public List<AuthSession> findExpiredUnreported(Instant now, int limit) {
        return repository.findExpiredUnreported(now, PageRequest.of(0, limit)).stream()
                .map(AuthSessionPersistenceEntity::toDomain)
                .toList();
    }
    @Override
    public boolean markExpiredReported(UUID sessionId, Instant reportedAt) {
        return repository.markExpiredReported(sessionId, reportedAt) > 0;
    }
}
