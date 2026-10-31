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
 * Шифротекст секрета адаптера (AES-GCM). Master key живёт вне БД
 * (env HGSDLC_EXTERNAL_GATE_SECRET_ENCRYPTION_KEY или OS keychain) и здесь не хранится.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "external_gate_secrets")
public class ExternalGateSecretEntity {
    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(nullable = false, columnDefinition = "text")
    private String ciphertext;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
