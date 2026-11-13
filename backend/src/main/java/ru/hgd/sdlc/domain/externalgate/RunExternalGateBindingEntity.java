package ru.hgd.sdlc.domain.externalgate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Immutable-снапшот конфигурации адаптера на момент старта Run: позднейшие
 * правки конфигурации команды не влияют на уже запущенный ран.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "run_external_gate_binding")
public class RunExternalGateBindingEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false, updatable = false)
    private UUID runId;

    @Column(name = "node_id", nullable = false, updatable = false, length = 160)
    private String nodeId;

    @Column(name = "adapter_id", nullable = false, updatable = false, length = 194)
    private String adapterId;

    @Column(name = "config_yaml", nullable = false, updatable = false, columnDefinition = "text")
    private String configYaml;

    @Column(name = "config_sha256", nullable = false, updatable = false, length = 64)
    private String configSha256;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "completion_mode", updatable = false, length = 16)
    private ExternalGateCompletionMode completionMode;

    @Column(name = "completion_timeout_seconds", updatable = false)
    private Integer completionTimeoutSeconds;

    @Column(name = "poll_interval_seconds", updatable = false)
    private Integer pollIntervalSeconds;

    @Column(name = "binding_source", nullable = false, updatable = false, length = 24)
    private String bindingSource;

    @Column(name = "bound_at", nullable = false, updatable = false)
    private Instant boundAt;
}
