package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Жизненный цикл секрета адаптера: неудачное создание/обновление не должно
 * сиротить секрет в хранилище и не должно оставлять адаптер со ссылкой на
 * удалённый секрет (иначе dispatch падает с SECRET_UNAVAILABLE).
 */
class ExternalAdapterConfigServiceSecretLifecycleTest {

    private FakeConfigRepository configRepository;
    private FakeSecretStore secretStore;
    private ExternalAdapterConfigService service;
    private RunExternalGateBindingRepository bindingRepository;

    @BeforeEach
    void setUp() {
        configRepository = new FakeConfigRepository();
        secretStore = new FakeSecretStore();
        bindingRepository = mock(RunExternalGateBindingRepository.class);
        ExternalGateProviderPort provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        when(provider.parseAndValidate(anyString())).thenReturn(new TestConfig(
                ExternalGateCompletionMode.POLLING, Duration.ofMinutes(30), Duration.ofSeconds(10)));
        service = new ExternalAdapterConfigService(
                configRepository,
                bindingRepository,
                new ExternalGateProviderRegistry(List.of(provider)),
                mock(ExternalHttpTransportPort.class),
                secretStore,
                new ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackTokenService(),
                new ExternalGateProperties());
    }

    private ExternalAdapterConfigService.CreateCommand command(String id, String secret) {
        return new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins", "Display " + id, "connection: {}", secret, false,
                ExternalGateCompletionMode.POLLING, null, null);
    }

    private String firstId() { return configRepository.rows.keySet().iterator().next(); }

    @Test
    void createConflictDoesNotOrphanSecret() {
        service.create(command("jenkins@one", "secret-one"));
        configRepository.failNextSave = true; // конфликт имени или PK при сохранении
        assertThatThrownBy(() -> service.create(command("jenkins@one", "secret-two")))
                .isInstanceOf(ValidationException.class);
        // адаптер не создан — и «промахнувшийся» секрет вычищен, а не копится в хранилище
        assertThat(secretStore.secrets).containsOnlyKeys("mem://1");
        assertThat(secretStore.secrets.get("mem://1"))
                .isEqualTo("secret-one".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void updateFailedSaveKeepsAdapterOnOldSecret() {
        service.create(command("jenkins@one", "secret-one"));
        configRepository.failNextSave = true;
        assertThatThrownBy(() -> service.update(firstId(),
                        new ExternalAdapterConfigService.UpdateCommand("New name", null, "secret-two", null, null, null, null)))
                .isInstanceOf(ValidationException.class);
        // ссылка откачена на старый секрет, старый жив, новый вычищен
        ExternalAdapterConfigEntity row = configRepository.rows.get(firstId());
        assertThat(row.getSecretRef()).isEqualTo("mem://1");
        assertThat(secretStore.secrets).containsOnlyKeys("mem://1");
        assertThat(service.resolveSecretValue(row)).isEqualTo("secret-one");
    }

    @Test
    void updateSuccessDeletesReplacedSecret() {
        service.create(command("jenkins@one", "secret-one"));
        service.update(firstId(),
                new ExternalAdapterConfigService.UpdateCommand(null, null, "secret-two", null, null, null, null));
        assertThat(secretStore.secrets).containsOnlyKeys("mem://2");
        assertThat(service.resolveSecretValue(configRepository.rows.get(firstId()))).isEqualTo("secret-two");
    }

    @Test
    void renamingAdapterKeepsServerId() {
        ExternalAdapterConfigEntity created = service.create(command("one", "secret-one"));
        assertThat(created.getId()).matches("jenkins@[0-9a-f]{32}");
        ExternalAdapterConfigEntity renamed = service.update(created.getId(),
                new ExternalAdapterConfigService.UpdateCommand("Renamed", null, null, null, null, null, null));
        assertThat(renamed.getId()).isEqualTo(created.getId());
        assertThat(renamed.getDisplayName()).isEqualTo("Renamed");
    }

    @Test
    void invalidUpdateDoesNotStoreNewOutboundSecret() {
        ExternalAdapterConfigEntity created = service.create(command("one", "secret-one"));
        assertThatThrownBy(() -> service.update(created.getId(),
                new ExternalAdapterConfigService.UpdateCommand(null, null, "secret-two", null,
                        ExternalGateCompletionMode.POLLING, 1, null)))
                .isInstanceOf(ValidationException.class);
        assertThat(secretStore.secrets).containsOnlyKeys("mem://1");
    }

    @Test
    void createFailureWithoutIntegrityViolationStillCleansSecret() {
        configRepository.failNextSaveWithRuntime = true;
        assertThatThrownBy(() -> service.create(command("jenkins@one", "secret-one")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(secretStore.secrets).isEmpty();
    }

    @Test
    void activeRunPreventsDeletionAndKeepsSecret() {
        var adapter = service.create(command("active", "secret-one"));
        when(bindingRepository.existsByAdapterIdAndRunStatusIn(
                org.mockito.ArgumentMatchers.eq(adapter.getId()), org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(true);
        assertThatThrownBy(() -> service.delete(adapter.getProjectId(), adapter.getId()))
                .isInstanceOf(ConflictException.class);
        assertThat(configRepository.rows.get(adapter.getId()).getDeletedAt()).isNull();
        assertThat(secretStore.secrets).containsKey(adapter.getSecretRef());
    }

    @Test
    void deleteHidesAdapterAndErasesSecret() {
        var adapter = service.create(command("finished", "secret-one"));
        service.delete(adapter.getProjectId(), adapter.getId());
        assertThatThrownBy(() -> service.get(adapter.getId()))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.NotFoundException.class);
        assertThat(secretStore.secrets).doesNotContainKey(adapter.getSecretRef());
    }

    @Test
    void failedSecretEraseCanBeRetriedThroughDelete() {
        var adapter = service.create(command("retry", "secret-one"));
        secretStore.failNextDelete = true;
        service.delete(adapter.getProjectId(), adapter.getId());
        assertThat(secretStore.secrets).containsKey(adapter.getSecretRef());
        assertThat(configRepository.rows.get(adapter.getId()).getSecretDeletedAt()).isNull();
        service.retryPendingSecretCleanup();
        assertThat(secretStore.secrets).doesNotContainKey(adapter.getSecretRef());
        assertThat(configRepository.rows.get(adapter.getId()).getSecretDeletedAt()).isNotNull();
    }

    private record TestConfig(
            ExternalGateCompletionMode completionMode,
            Duration timeout,
            Duration pollInterval
    ) implements ExternalGateProviderPort.ProviderConfig {
    }

    private static final class FakeSecretStore implements SecretStorePort {
        private final Map<String, byte[]> secrets = new HashMap<>();
        private int seq;
        private boolean failNextDelete;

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
            if (failNextDelete) {
                failNextDelete = false;
                throw new IllegalStateException("temporary unavailable");
            }
            secrets.remove(reference);
        }
    }

    private static final class FakeConfigRepository implements ExternalAdapterConfigRepository {
        private final Map<String, ExternalAdapterConfigEntity> rows = new HashMap<>();
        private boolean failNextSave;
        private boolean failNextSaveWithRuntime;

        @Override
        public List<ExternalAdapterConfigEntity> findByProjectId(UUID projectId) {
            return List.copyOf(rows.values());
        }

        @Override
        public List<ExternalAdapterConfigEntity> findActiveByProjectIdAndProviderType(UUID projectId, String providerType) {
            return List.of();
        }

        @Override
        public Optional<ExternalAdapterConfigEntity> findById(String id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<ExternalAdapterConfigEntity> lockById(String id) {
            return findById(id);
        }

        @Override
        public ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity) {
            if (failNextSave || failNextSaveWithRuntime) {
                boolean integrity = failNextSave;
                failNextSave = false;
                failNextSaveWithRuntime = false;
                throw integrity
                        ? new DataIntegrityViolationException(
                                "duplicate key value violates unique constraint \"uq_external_adapter_name\"")
                        : new IllegalStateException("boom");
            }
            rows.put(entity.getId(), entity);
            return entity;
        }

        @Override
        public void deleteById(String id) {
            rows.remove(id);
        }

        @Override
        public Optional<ExternalAdapterStatus> findStatusById(String id) {
            return findById(id).map(ExternalAdapterConfigEntity::getStatus);
        }

        @Override
        public void markSecretDeletedAndFinalize(String id) {
            rows.get(id).setSecretDeletedAt(Instant.now());
        }

        @Override
        public List<ExternalAdapterConfigEntity> findPendingSecretCleanup() {
            return rows.values().stream().filter(row -> row.getDeletedAt() != null
                    && row.getSecretDeletedAt() == null).toList();
        }
    }
}
