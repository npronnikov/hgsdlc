package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.transaction.annotation.Transactional;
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
    public AuthSessionRepositoryImpl(AuthSessionJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public AuthSession save(AuthSession session) {
        return repository.save(session);
    }
    @Override
    public Optional<AuthSession> findByToken(String token) {
        return repository.findByToken(token);
    }
    @Override
    public Optional<AuthSession> findByTokenWithUser(String token) {
        return repository.findByTokenWithUser(token);
    }
    @Override
    public void delete(AuthSession session) {
        repository.delete(session);
    }
    @Override
    public long deleteByUserId(UUID userId) {
        return repository.deleteByUserId(userId);
    }
    @Override
    public void deleteByExpiresAtBefore(Instant now) {
        repository.deleteByExpiresAtBefore(now);
    }
    @Override
    public List<AuthSession> findExpiredUnreported(Instant now, int limit) {
        return repository.findExpiredUnreported(now, PageRequest.of(0, limit));
    }
    @Override
    public boolean markExpiredReported(UUID sessionId, Instant reportedAt) {
        return repository.markExpiredReported(sessionId, reportedAt) > 0;
    }
}
