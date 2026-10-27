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
 * Одна запись результата generic-колбека внешней системы:
 * POST /api/external-gates/callback/{runId}/{gateId} с {status, details}.
 * details — произвольный JSON от внешней системы (как есть), статус — сырая строка
 * (success/failure/…); терминальные значения двигают гейт, прочие только журналируются.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "external_gate_callback")
public class ExternalGateCallbackEntity {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "run_id", nullable = false, updatable = false)
    private UUID runId;

    @Column(name = "execution_id", nullable = false, updatable = false)
    private UUID executionId;

    /** Сырой статус из тела колбека (success/failure/…). */
    @Column(nullable = false, length = 64)
    private String status;

    /** Произвольный JSON details, приведённый к строке. */
    @Column(name = "details_json", columnDefinition = "text")
    private String detailsJson;

    /** Ключ идемпотентности (event-id или sha тела): повтор доставки не плодит строки. */
    @Column(length = 200)
    private String dedupeKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
