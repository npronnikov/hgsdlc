package ru.hgd.sdlc.domain.externalgate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
 * Один request/response exchange (trigger, poll, callback, evidence).
 * Retention: journal хранит первый exchange (TRIGGER) и последние девять.
 * Секретные заголовки и credential-подобные тела редактируются до записи.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "external_gate_exchange")
public class ExternalGateExchangeEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "execution_id", nullable = false, updatable = false)
    private UUID executionId;

    @Column(name = "sequence_no", nullable = false, updatable = false)
    private int sequenceNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 12)
    private ExternalGateExchangeDirection direction;

    @Column(name = "exchange_type", nullable = false, updatable = false, length = 40)
    private String exchangeType;

    @Column(name = "dedupe_key", updatable = false, length = 200)
    private String dedupeKey;

    @Column(name = "duplicate_count", nullable = false)
    @Builder.Default
    private int duplicateCount = 0;

    @Column(name = "request_method", nullable = false, updatable = false, length = 12)
    private String requestMethod;

    @Column(name = "request_url", nullable = false, updatable = false, columnDefinition = "text")
    private String requestUrl;

    @Column(name = "request_headers_json", updatable = false, columnDefinition = "text")
    private String requestHeadersJson;

    @Column(name = "request_body", updatable = false, columnDefinition = "text")
    private String requestBody;

    @Column(name = "response_code")
    private Integer responseCode;

    @Column(name = "response_headers_json", columnDefinition = "text")
    private String responseHeadersJson;

    @Column(name = "response_body", columnDefinition = "text")
    private String responseBody;

    @Column(length = 24)
    private String observation;

    @Column(name = "error_code", length = 64)
    private String errorCode;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
