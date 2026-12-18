package ru.hgd.sdlc.domain.externalgate;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Командная конфигурация внешнего адаптера: строковый ID вида
 * {@code jenkins@payments_team}, provider config только как YAML (единственное
 * представление), секрет — opaque ссылкой secret_ref, значение никогда в БД.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExternalAdapterConfigEntity {
    private String id;

    private UUID projectId;

    private String providerType;

    private String displayName;

    private String activeDisplayName;

    private Instant deletedAt;

    private Instant secretDeletedAt;

    private String configYaml;

    private String configSha256;

    private String secretRef;

    @Builder.Default
    private ExternalAdapterStatus status = ExternalAdapterStatus.PROVISIONING;

    /** Механизм получения результата гейта: из БД, а не из YAML провайдера. */
    @Builder.Default
    private ExternalGateCompletionMode completionMode = ExternalGateCompletionMode.POLLING;

    @Builder.Default
    private int completionTimeoutSeconds = 2700;

    private String callbackTokenHash;

    private Instant callbackTokenIssuedAt;

    private Instant createdAt;

    private Instant updatedAt;

    private long resourceVersion;
}
