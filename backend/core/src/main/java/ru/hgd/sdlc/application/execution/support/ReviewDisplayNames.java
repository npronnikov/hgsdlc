package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Current profile labels only; each caller retains the username recorded with its own entry. */
@Component
public class ReviewDisplayNames {
    private final UserIdentityQueries users;

    public ReviewDisplayNames(UserIdentityQueries users) { this.users = users; }

    public Map<UUID, String> resolve(Set<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        var names = new HashMap<UUID, String>();
        users.findAllById(ids).forEach(user -> {
            if (user.getDisplayName() != null && !user.getDisplayName().isBlank()) {
                names.put(user.getId(), user.getDisplayName());
            }
        });
        return names;
    }

    public String resolveActor(String actorType, String actorId) {
        if (!"HUMAN".equals(actorType) || actorId == null) return null;
        return users.findByUsername(actorId)
                .map(user -> user.getDisplayName() == null || user.getDisplayName().isBlank()
                        ? user.getUsername() : user.getDisplayName())
                .orElse(actorId);
    }
}
