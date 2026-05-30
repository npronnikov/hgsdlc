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
@Table(name = "run_inbound_hook", uniqueConstraints = @UniqueConstraint(columnNames = {"run_id", "hook_id"}))
public class RunInboundHookEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "hook_id", nullable = false)
    private UUID hookId;

    @Column(length = 128)
    private String status;

    @Column(name = "hook_value", columnDefinition = "TEXT")
    private String value;

    @Column(name = "payload_json", columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "external_url", length = 2048)
    private String externalUrl;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
