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
@Table(name = "outbound_hook")
public class OutboundHookEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, unique = true, length = 128)
    private String name;

    @Column(name = "display_name", nullable = false, length = 255)
    private String displayName;

    @Column(nullable = false, length = 2048)
    private String url;

    @Column(nullable = false, length = 16)
    private String method;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 64)
    private WebhookEvent event;

    @Column(name = "header_name", nullable = false, length = 128)
    private String headerName;

    @Column(length = 2048)
    private String token;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
