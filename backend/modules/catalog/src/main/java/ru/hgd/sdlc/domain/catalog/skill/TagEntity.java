package ru.hgd.sdlc.domain.catalog.skill;

import lombok.*;

import java.time.Instant;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TagEntity {
    private String code;

    private String name;

    private Instant createdAt;

    private Instant updatedAt;
}
