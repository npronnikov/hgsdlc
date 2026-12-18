package ru.hgd.sdlc.domain.catalog.skill;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkillFileEntity {
    private UUID id;

    private UUID skillVersionId;

    private String path;

    private SkillFileRole role;

    private String mediaType;

    private boolean executable;

    private String textContent;

    private long sizeBytes;

    private Instant createdAt;

    private Instant updatedAt;
}
