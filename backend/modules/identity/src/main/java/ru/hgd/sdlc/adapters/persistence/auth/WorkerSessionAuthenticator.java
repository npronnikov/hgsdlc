package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;
import java.util.Set;

public final class WorkerSessionAuthenticator implements WorkerSessionQuery {
    private final JdbcTemplate jdbc;
    private final UserIdentityQueries users;

    public WorkerSessionAuthenticator(JdbcTemplate jdbc, UserIdentityQueries users) {
        this.jdbc = jdbc;
        this.users = users;
    }

    @Override
    public KeyUser authenticateOwnerRead(UUID keyId, UUID actorUserId) {
        var projects = jdbc.queryForList("""
                SELECT p.project_id
                FROM api_keys k JOIN api_key_allowed_projects p ON p.api_key_id = k.id
                WHERE k.id = ? AND k.key_type = 'USER' AND k.actor_user_id = ?
                  AND k.revoked_at IS NULL AND k.expires_at > CURRENT_TIMESTAMP
                """, String.class, keyId, actorUserId);
        if (projects.isEmpty()) {
            return null;
        }
        return users.findById(actorUserId).filter(User::isEnabled)
                .map(user -> new KeyUser(user, Set.copyOf(projects))).orElse(null);
    }

    @Override
    public User authenticate(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        // The worker can authenticate a presented session without reading stored session hashes.
        UUID userId = jdbc.queryForObject("SELECT public.hgsdlc_worker_session_user(?)", UUID.class, SessionTokenHasher.hash(token));
        return userId == null ? null : users.findById(userId).orElse(null);
    }
}
