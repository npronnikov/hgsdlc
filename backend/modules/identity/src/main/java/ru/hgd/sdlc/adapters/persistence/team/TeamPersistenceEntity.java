package ru.hgd.sdlc.adapters.persistence.team;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;

import java.time.Instant;
import java.util.UUID;

@Entity(name = "Team")
@Table(name = "teams")
@Getter
@NoArgsConstructor
public class TeamPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "default_team", nullable = false)
    private boolean defaultTeam;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private TeamStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    static TeamPersistenceEntity fromDomain(Team team) {
        TeamPersistenceEntity entity = new TeamPersistenceEntity();
        entity.id = team.getId();
        entity.name = team.getName();
        entity.defaultTeam = team.isDefaultTeam();
        entity.status = team.getStatus();
        entity.createdAt = team.getCreatedAt();
        entity.updatedAt = team.getUpdatedAt();
        entity.resourceVersion = team.getResourceVersion();
        return entity;
    }

    Team toDomain() {
        return Team.builder().id(id).name(name).defaultTeam(defaultTeam).status(status)
                .createdAt(createdAt).updatedAt(updatedAt).resourceVersion(resourceVersion).build();
    }
}
