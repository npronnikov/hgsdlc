package ru.hgd.sdlc.domain.project;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProjectRepositoryEntity {
    private UUID id;

    private UUID projectId;

    private String alias;

    private String repoUrl;

    private String defaultBranch;

    private Instant createdAt;

    private Instant updatedAt;

    private long resourceVersion;
}
