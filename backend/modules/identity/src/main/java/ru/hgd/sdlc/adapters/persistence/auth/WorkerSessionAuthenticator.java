package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.auth.SessionTokenHasher;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public final class WorkerSessionAuthenticator implements WorkerSessionQuery {
    private final JdbcTemplate jdbc;
    private final UserIdentityQueries users;

    public WorkerSessionAuthenticator(JdbcTemplate jdbc, UserIdentityQueries users) {
        this.jdbc = jdbc;
        this.users = users;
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
