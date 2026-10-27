package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Completion-параметры адаптера (mode/timeout/pollInterval) — поля БД: CRUD
 * нормализует их и разрешает CALLBACK только при включённом inbound-канале
 * с публичным base URL (иначе колбеки физически не дойдут).
 */
class ExternalAdapterConfigCompletionTest {

    private FakeRepo repo;
    private static final UUID LIVE_KEY_ID = UUID.randomUUID();

    private ExternalGateProperties properties;
    private ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository apiKeyRepo;
    private ExternalAdapterConfigService service;

    @BeforeEach
    void setUp() {
        repo = new FakeRepo();
        apiKeyRepo = mock(ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository.class);
        when(apiKeyRepo.findById(any())).thenReturn(Optional.empty());
        ru.hgd.sdlc.domain.auth.ApiKeyEntity liveKey = mock(ru.hgd.sdlc.domain.auth.ApiKeyEntity.class);
        when(liveKey.getId()).thenReturn(LIVE_KEY_ID);
        when(liveKey.getRevokedAt()).thenReturn(null);
        when(apiKeyRepo.findById(LIVE_KEY_ID)).thenReturn(Optional.of(liveKey));
        properties = new ExternalGateProperties();
        ExternalGateProviderPort provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        when(provider.parseAndValidate(anyString())).thenReturn(new TestConfig());
        service = new ExternalAdapterConfigService(
                repo,
                mock(RunExternalGateBindingRepository.class),
                new ExternalGateProviderRegistry(List.of(provider)),
                mock(ExternalHttpTransportPort.class),
                new InMemStore(),
                apiKeyRepo,
                properties);
    }

    private record TestConfig() implements ExternalGateProviderPort.ProviderConfig {
    }

    @Test
    void callbackApiKeyValidatedAndOnlyForCallbackMode() {
        properties.setPublicBaseUrl("https://hgsdlc.ru");
        UUID keyId = UUID.randomUUID();
        ru.hgd.sdlc.domain.auth.ApiKeyEntity activeKey = mock(ru.hgd.sdlc.domain.auth.ApiKeyEntity.class);
        when(activeKey.getId()).thenReturn(keyId);
        when(activeKey.getRevokedAt()).thenReturn(null);
        when(apiKeyRepo.findById(keyId)).thenReturn(Optional.of(activeKey));

        // CALLBACK + валидный ключ — сохраняется
        service.create(new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins@one", "jenkins", "Jenkins", "connection: {}", "s", true,
                ExternalGateCompletionMode.CALLBACK, 600, null, keyId));
        assertThat(repo.rows.get("jenkins@one").getCallbackApiKeyId()).isEqualTo(keyId);

        // в POLLING ключ принудительно сбрасывается в null, даже если передан
        service.update("jenkins@one", new ExternalAdapterConfigService.UpdateCommand(
                null, null, null, null, ExternalGateCompletionMode.POLLING, null, null, keyId));
        assertThat(repo.rows.get("jenkins@one").getCallbackApiKeyId()).isNull();
    }

    @Test
    void callbackApiKeyMustExistAndBeActive() {
        properties.setPublicBaseUrl("https://hgsdlc.ru");
        UUID unknown = UUID.randomUUID();
        assertThatThrownBy(() -> service.create(new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins@two", "jenkins", "J2", "connection: {}", "s", true,
                ExternalGateCompletionMode.CALLBACK, 600, null, unknown)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("callback_api_key_id");

        UUID revoked = UUID.randomUUID();
        ru.hgd.sdlc.domain.auth.ApiKeyEntity revokedKey = mock(ru.hgd.sdlc.domain.auth.ApiKeyEntity.class);
        when(revokedKey.getId()).thenReturn(revoked);
        when(revokedKey.getRevokedAt()).thenReturn(java.time.Instant.now());
        when(apiKeyRepo.findById(revoked)).thenReturn(Optional.of(revokedKey));
        assertThatThrownBy(() -> service.create(new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins@three", "jenkins", "J3", "connection: {}", "s", true,
                ExternalGateCompletionMode.CALLBACK, 600, null, revoked)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("active");
    }

    private static final class InMemStore implements SecretStorePort {
        private final Map<String, byte[]> secrets = new HashMap<>();
        private int seq;

        @Override
        public String store(byte[] value) {
            String ref = "mem://" + (++seq);
            secrets.put(ref, value);
            return ref;
        }

        @Override
        public byte[] resolve(String reference) {
            byte[] value = secrets.get(reference);
            if (value == null) {
                throw new IllegalStateException("Secret not found: " + reference);
            }
            return value;
        }

        @Override
        public void delete(String reference) {
            secrets.remove(reference);
        }
    }

    private static final class FakeRepo implements ExternalAdapterConfigRepository {
        private final Map<String, ExternalAdapterConfigEntity> rows = new HashMap<>();

        @Override
        public List<ExternalAdapterConfigEntity> findByTeamId(UUID teamId) {
            return List.copyOf(rows.values());
        }

        @Override
        public List<ExternalAdapterConfigEntity> findActiveByTeamAndProviderType(UUID teamId, String providerType) {
            return List.of();
        }

        @Override
        public Optional<ExternalAdapterConfigEntity> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity) {
            rows.put(entity.getId(), entity);
            return entity;
        }

        @Override
        public void deleteById(String id) {
            rows.remove(id);
        }

        @Override
        public Optional<ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus> findStatusById(String id) {
            return findById(id).map(ExternalAdapterConfigEntity::getStatus);
        }
    }

    private ExternalAdapterConfigService.CreateCommand command(
            ExternalGateCompletionMode mode, Integer timeout, Integer pollInterval) {
        return new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins@one", "jenkins", "Jenkins", "connection: {}", "s3cret", true,
                mode, timeout, pollInterval,
                mode == ExternalGateCompletionMode.CALLBACK ? LIVE_KEY_ID : null);
    }

    @Test
    void nullsDefaultToPollingWithCanonicalTimeouts() {
        service.create(command(null, null, null));
        ExternalAdapterConfigEntity row = repo.rows.get("jenkins@one");
        assertThat(row.getCompletionMode()).isEqualTo(ExternalGateCompletionMode.POLLING);
        assertThat(row.getCompletionTimeoutSeconds()).isEqualTo(2700);
        assertThat(row.getPollIntervalSeconds()).isEqualTo(10);
    }

    @Test
    void outOfRangeValuesAreRejectedNotClamped() {
        // таймаут: [1m, 24h]; интервал: [5s, 10m] — молчаливое clamping скрыло бы
        // опечатку конфигурации, поэтому явная ошибка валидации
        assertThatThrownBy(() -> service.create(command(ExternalGateCompletionMode.POLLING, 10, 1)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("completion_timeout_seconds");
        assertThatThrownBy(() -> service.create(command(ExternalGateCompletionMode.POLLING, null, 700)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("poll_interval_seconds");
        assertThat(repo.rows).isEmpty();
    }

    @Test
    void callbackModeRequiresPublicBaseUrlAndApiKey() {
        // без публичного base URL внешний мир не видит колбек-эндпоинт
        assertThatThrownBy(() -> service.create(command(ExternalGateCompletionMode.CALLBACK, 600, null)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("public-base-url");

        properties.setPublicBaseUrl("https://hgsdlc.ru");
        // base URL есть, но ключ колбека не выбран — ошибка обязательности
        assertThatThrownBy(() -> service.create(new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins@nokey", "jenkins", "NoKey", "connection: {}", "s", true,
                ExternalGateCompletionMode.CALLBACK, 600, null, null)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ValidationException.class)
                .hasMessageContaining("callback_api_key_id is required");

        service.create(command(ExternalGateCompletionMode.CALLBACK, 600, null));
        assertThat(repo.rows.get("jenkins@one").getCompletionMode())
                .isEqualTo(ExternalGateCompletionMode.CALLBACK);
    }

    @Test
    void updateKeepsEntityCompletionWhenCommandOmitsIt() {
        properties.setPublicBaseUrl("https://hgsdlc.ru");
        service.create(command(ExternalGateCompletionMode.CALLBACK, 1200, 30));
        // update только имени: completion-поля не сбрасываются в дефолты
        service.update("jenkins@one", new ExternalAdapterConfigService.UpdateCommand(
                "New name", null, null, null, null, null, null, null));
        ExternalAdapterConfigEntity row = repo.rows.get("jenkins@one");
        assertThat(row.getDisplayName()).isEqualTo("New name");
        assertThat(row.getCompletionMode()).isEqualTo(ExternalGateCompletionMode.CALLBACK);
        assertThat(row.getCompletionTimeoutSeconds()).isEqualTo(1200);
        assertThat(row.getPollIntervalSeconds()).isEqualTo(30);
    }
}
