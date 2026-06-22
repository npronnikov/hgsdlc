package ru.hgd.sdlc.domain.webhook;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "inbound_hook")
public class InboundHookEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 128)
    private String name;

    @Column(name = "display_name", nullable = false, length = 255)
    private String displayName;

    @Column(name = "require_api_key", nullable = false)
    private boolean requireApiKey;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
