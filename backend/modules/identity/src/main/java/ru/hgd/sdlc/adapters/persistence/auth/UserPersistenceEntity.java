package ru.hgd.sdlc.adapters.persistence.auth;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Entity(name = "User")
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class UserPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 128)
    private String username;

    @Column(nullable = false, length = 255)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "global_role", length = 64)
    private GlobalRole globalRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "team_role", length = 64)
    private TeamRole teamRole;

    @Column(name = "team_id")
    private UUID teamId;

    @Enumerated(EnumType.STRING)
    @Column(length = 64)
    private Role role;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 64)
    private Set<Role> roles = new HashSet<>();

    @Column(length = 255)
    private String passwordHash;

    @Column(nullable = false)
    private boolean enabled;

    @Column(nullable = false)
    private Instant createdAt;

    static UserPersistenceEntity fromDomain(User user) {
        UserPersistenceEntity entity = new UserPersistenceEntity();
        entity.id = user.getId();
        entity.username = user.getUsername();
        entity.displayName = user.getDisplayName();
        entity.globalRole = user.getGlobalRole();
        entity.teamRole = user.getTeamRole();
        entity.teamId = user.getTeamId();
        entity.role = user.getRole();
        entity.roles = user.getRoles() == null ? new HashSet<>() : new HashSet<>(user.getRoles());
        entity.passwordHash = user.getPasswordHash();
        entity.enabled = user.isEnabled();
        entity.createdAt = user.getCreatedAt();
        return entity;
    }

    public User toDomain() {
        return User.builder().id(id).username(username).displayName(displayName).globalRole(globalRole)
                .teamRole(teamRole).teamId(teamId).role(role).roles(new HashSet<>(roles))
                .passwordHash(passwordHash).enabled(enabled).createdAt(createdAt).build();
    }
}
