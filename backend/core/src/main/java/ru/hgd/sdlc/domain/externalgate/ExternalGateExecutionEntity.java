package ru.hgd.sdlc.domain.externalgate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Одна попытка узла external_gate: durable-состояние ожидания внешней системы.
 * Ровно один механизм: POLLING живёт в next_poll_at/poll_count, CALLBACK —
 * в привязанном API-ключе адаптера. Попытка ретрая = новая node_execution.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "external_gate_execution")
public class ExternalGateExecutionEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false, updatable = false)
    private UUID runId;

    @Column(name = "node_execution_id", nullable = false, updatable = false)
    private UUID nodeExecutionId;

    /** Epoch captured when this gate attempt was opened; old callbacks retain it after restart. */
    @Column(name = "debug_continuation_epoch", nullable = false, updatable = false)
    @Builder.Default
    private long debugContinuationEpoch = 0;

    @Column(name = "node_id", nullable = false, updatable = false, length = 160)
    private String nodeId;

    @Column(name = "binding_id", nullable = false, updatable = false)
    private UUID bindingId;

    @Column(name = "adapter_id", nullable = false, updatable = false, length = 194)
    private String adapterId;

    @Column(name = "provider_type", nullable = false, updatable = false, length = 64)
    private String providerType;

    @Enumerated(EnumType.STRING)
    @Column(name = "completion_mode", nullable = false, updatable = false, length = 16)
    private ExternalGateCompletionMode completionMode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ExternalGateExecutionStatus status;

    @Column(name = "poll_interval_seconds", updatable = false)
    private Integer pollIntervalSeconds;

    @Column(name = "deadline_at", nullable = false)
    private Instant deadlineAt;

    @Column(name = "external_phase", length = 24)
    private String externalPhase;

    @Column(name = "external_locator", columnDefinition = "text")
    private String externalLocator;

    @Column(name = "next_poll_at")
    private Instant nextPollAt;

    @Column(name = "poll_count", nullable = false)
    @Builder.Default
    private int pollCount = 0;

    @Column(name = "dispatch_attempts", nullable = false)
    @Builder.Default
    private int dispatchAttempts = 0;

    @Column(name = "next_dispatch_at")
    private Instant nextDispatchAt;


    /** Куда внешняя система должна отправить результат (режим CALLBACK). */
    @Column(name = "callback_url", length = 512)
    private String callbackUrl;

    @Column(name = "terminal_exchange_id")
    private UUID terminalExchangeId;

    @Column(length = 32)
    private String route;

    @Column(name = "step_summary_json", columnDefinition = "text")
    private String stepSummaryJson;

    @Column(name = "error_code", length = 128)
    private String errorCode;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    /** Последняя мутация строки: возраст RESOLVING отличает живую резолюцию от осиротевшей. */
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "resource_version", nullable = false)
    private long resourceVersion;

    @PrePersist
    void persistTimestamp() {
        updatedAt = Instant.now();
    }

    @PreUpdate
    void updateTimestamp() {
        updatedAt = Instant.now();
    }
}
