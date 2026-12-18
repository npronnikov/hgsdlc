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
@Table(name = "outbound_hook_record")
public class OutboundHookRecordEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "hook_id", nullable = false)
    private UUID hookId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 64)
    private WebhookEvent event;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(columnDefinition = "TEXT")
    private String error;

    @Column(name = "fired_at", nullable = false)
    private Instant firedAt;
}
