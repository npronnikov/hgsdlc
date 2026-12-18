package ru.hgd.sdlc.adapters.persistence.catalog.skill;

import ru.hgd.sdlc.domain.catalog.skill.*;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.*;

import java.time.Instant;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity(name = "TagEntity")
@Table(name = "tags")
public class TagPersistenceEntity {
    @Id
    @Column(nullable = false, updatable = false, length = 128)
    private String code;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static TagPersistenceEntity fromDomain(TagEntity value) {
        return TagPersistenceEntity.builder()
                .code(value.getCode())
                .name(value.getName())
                .createdAt(value.getCreatedAt())
                .updatedAt(value.getUpdatedAt())
                .build();
    }

    public TagEntity toDomain() {
        return TagEntity.builder()
                .code(code)
                .name(name)
                .createdAt(createdAt)
                .updatedAt(updatedAt)
                .build();
    }
}
