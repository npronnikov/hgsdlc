package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import ru.hgd.sdlc.domain.catalog.skill.*;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "SkillFileEntity")
@Table(name = "skill_files")
public class SkillFilePersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "skill_version_id", nullable = false)
    private UUID skillVersionId;

    @Column(name = "path", nullable = false, length = 1024)
    private String path;

    @Convert(converter = SkillFileRoleConverter.class)
    @Column(name = "role", nullable = false, length = 32)
    private SkillFileRole role;

    @Column(name = "media_type", nullable = false, length = 128)
    private String mediaType;

    @Column(name = "is_executable", nullable = false)
    private boolean executable;

    @Column(name = "text_content", nullable = false, columnDefinition = "TEXT")
    private String textContent;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static SkillFilePersistenceEntity fromDomain(SkillFileEntity value) {
        return SkillFilePersistenceEntity.builder()
                .id(value.getId())
                .skillVersionId(value.getSkillVersionId())
                .path(value.getPath())
                .role(value.getRole())
                .mediaType(value.getMediaType())
                .executable(value.isExecutable())
                .textContent(value.getTextContent())
                .sizeBytes(value.getSizeBytes())
                .createdAt(value.getCreatedAt())
                .updatedAt(value.getUpdatedAt())
                .build();
    }

    public SkillFileEntity toDomain() {
        return SkillFileEntity.builder()
                .id(id)
                .skillVersionId(skillVersionId)
                .path(path)
                .role(role)
                .mediaType(mediaType)
                .executable(executable)
                .textContent(textContent)
                .sizeBytes(sizeBytes)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }
}
