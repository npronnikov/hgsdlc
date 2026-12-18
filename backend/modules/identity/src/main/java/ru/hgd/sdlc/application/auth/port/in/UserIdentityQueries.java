package ru.hgd.sdlc.application.auth.port.in;

import ru.hgd.sdlc.domain.auth.User;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Read-only actor lookup. Consumers cannot provision, modify or delete identities. */
public interface UserIdentityQueries {
    Optional<User> findByUsername(String username);
    Optional<User> findById(UUID id);
    List<User> findAllById(Collection<UUID> ids);
    List<User> findAllByOrderByCreatedAtAsc();
    List<User> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId);
}
