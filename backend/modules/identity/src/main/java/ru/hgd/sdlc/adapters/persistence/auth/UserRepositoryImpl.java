package ru.hgd.sdlc.adapters.persistence.auth;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.event.UserIdentityChanged;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class UserRepositoryImpl implements UserRepository {
    private final UserJpaRepository repository;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    public UserRepositoryImpl(UserJpaRepository repository, JdbcTemplate jdbc, ApplicationEventPublisher events) {
        this.repository = repository;
        this.jdbc = jdbc;
        this.events = events;
    }
    @Override
    public Optional<User> findByUsername(String username) {
        return repository.findByUsername(username).map(UserPersistenceEntity::toDomain);
    }
    @Override
    public Optional<User> findByIdentityLink(String issuer, String subject) {
        return repository.findByIdentityLink(issuer, subject).map(UserPersistenceEntity::toDomain);
    }
    @Override
    public Optional<User> findById(UUID id) {
        return repository.findById(id).map(UserPersistenceEntity::toDomain);
    }
    @Override
    public List<User> findAllById(Collection<UUID> ids) {
        return repository.findAllById(ids).stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<User> findAllByOrderByCreatedAtAsc() {
        return repository.findAllByOrderByCreatedAtAsc().stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<User> findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(UUID teamId) {
        return repository.findByTeamIdAndEnabledTrueOrderByCreatedAtAsc(teamId).stream().map(UserPersistenceEntity::toDomain).toList();
    }
    @Override
    public boolean existsAny() {
        return repository.existsAny();
    }
    @Override
    public User save(User user) {
        Identity previous = lockIdentity(user.getId());
        User saved = repository.save(UserPersistenceEntity.fromDomain(user)).toDomain();
        publishChange(saved.getId(), previous, Identity.of(saved));
        return saved;
    }
    @Override
    public List<User> saveAll(List<User> users) {
        Map<UUID, Identity> previous = new HashMap<>();
        users.stream().map(User::getId).distinct().sorted().forEach(id -> previous.put(id, lockIdentity(id)));
        List<User> saved = repository.saveAll(users.stream().map(UserPersistenceEntity::fromDomain).toList())
                .stream().map(UserPersistenceEntity::toDomain).toList();
        saved.forEach(user -> publishChange(user.getId(), previous.get(user.getId()), Identity.of(user)));
        return saved;
    }
    @Override
    public void delete(User user) {
        Identity previous = lockIdentity(user.getId());
        repository.deleteById(user.getId());
        if (previous != null) publishChange(user.getId(), previous, null);
    }

    private Identity lockIdentity(UUID userId) {
        // The detached command may have read the user before a concurrent profile update.
        // Compare with the actual prior row under the same lock as its eventual write.
        return jdbc.query("""
                SELECT username, display_name, team_id, team_role, enabled FROM users WHERE id = ? FOR UPDATE
                """, (row, index) -> new Identity(row.getString("username"), row.getString("display_name"),
                row.getObject("team_id", UUID.class), row.getString("team_role") == null
                ? null : TeamRole.valueOf(row.getString("team_role")), row.getBoolean("enabled")), userId)
                .stream().findFirst().orElse(null);
    }

    private void publishChange(UUID userId, Identity previous, Identity saved) {
        boolean attribution = previous == null || saved == null || !Objects.equals(previous.displayName(), saved.displayName());
        Candidate before = previous == null ? null : previous.candidate();
        Candidate after = saved == null ? null : saved.candidate();
        var teams = new HashSet<UUID>();
        if (!Objects.equals(before, after)) {
            if (before != null) teams.add(before.teamId());
            if (after != null) teams.add(after.teamId());
        }
        if (attribution || !teams.isEmpty()) events.publishEvent(new UserIdentityChanged(userId, attribution, teams));
    }

    private record Identity(String username, String displayName, UUID teamId, TeamRole teamRole, boolean enabled) {
        static Identity of(User user) {
            return new Identity(user.getUsername(), user.getDisplayName(), user.getTeamId(), user.getTeamRole(), user.isEnabled());
        }

        Candidate candidate() {
            return enabled && teamId != null && teamRole != null ? new Candidate(teamId, teamRole, username, displayName) : null;
        }
    }

    private record Candidate(UUID teamId, TeamRole role, String username, String displayName) { }
}
