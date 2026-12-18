package ru.hgd.sdlc.domain.team;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Team {
    private UUID id;

    private String name;

    private boolean defaultTeam;

    private TeamStatus status;

    private Instant createdAt;

    private Instant updatedAt;

    private long resourceVersion;
}
