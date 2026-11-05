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
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackTokenService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

import java.time.Duration;
import java.util.ArrayList;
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
 * V08/P02: display_name 160 проверяется до записи секрета; integrity-конфликт
 * классифицируется только по allowlist известных ограничений, неизвестные
 * пробрасываются как 5xx без маскировки под «уже существует».
 */
class ExternalAdapterConfigServiceStorageTest {

    private FakeConfigRepository configRepository;
    private FakeSecretStore secretStore;
    private ExternalAdapterConfigService service;

    @BeforeEach
    void setUp() {
        configRepository = new FakeConfigRepository();
        secretStore = new FakeSecretStore();
        ExternalGateProviderPort provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        when(provider.parseAndValidate(anyString())).thenReturn(new TestConfig(
                ExternalGateCompletionMode.POLLING, Duration.ofMinutes(30), Duration.ofSeconds(10)));
        service = new ExternalAdapterConfigService(
                configRepository,
                mock(RunExternalGateBindingRepository.class),
                new ExternalGateProviderRegistry(List.of(provider)),
                mock(ExternalHttpTransportPort.class),
                secretStore,
                new ExternalGateCallbackTokenService(),
                new ExternalGateProperties());
    }

    private ExternalAdapterConfigService.CreateCommand command(String displayName, String secret) {
        return new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins", displayName, "connection: {}", secret, false,
                ExternalGateCompletionMode.POLLING, null, null);
    }

    @Test
    void displayNameAtLimitIsAccepted() {
        ExternalAdapterConfigEntity created = service.create(command("д".repeat(160), "secret"));
        assertThat(created.getDisplayName()).isEqualTo("д".repeat(160));
    }

    @Test
    void displayNameOverLimitRejectedBeforeSecretStorage() {
        assertThatThrownBy(() -> service.create(command("x".repeat(161), "super-secret-token")))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo(ViolationCodes.MAX_LENGTH);
                    assertThat(violation.path()).isEqualTo("/displayName");
                    assertThat(violation.message()).contains("160");
                    assertThat(ex.getMessage()).doesNotContain("super-secret-token");
                });
        // отклонённый вход не оставляет ни адаптера, ни секрета
        assertThat(configRepository.rows).isEmpty();
        assertThat(secretStore.stored).isEmpty();
    }

    @Test
    void displayNameIsNormalizedBeforeStorage() {
        ExternalAdapterConfigEntity created = service.create(command("  Padded Name  ", "secret"));
        assertThat(created.getDisplayName()).isEqualTo("Padded Name");
        assertThat(created.getActiveDisplayName()).isEqualTo("Padded Name");
    }

    @Test
    void displayNameWithNullCharacterRejected() {
        assertThatThrownBy(() -> service.create(command("bad\u0000name", "secret")))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).code()).isEqualTo(ViolationCodes.INVALID_TEXT));
        assertThat(secretStore.stored).isEmpty();
    }

    @Test
    void knownUniqueConstraintBecomesDuplicateViolationAndCleansSecret() {
        configRepository.failNextSave =
                new DataIntegrityViolationException(
                        "duplicate key value violates unique constraint \"uq_external_adapter_name\"");
        assertThatThrownBy(() -> service.create(command("taken-name", "super-secret-token")))
                .isInstanceOfSatisfying(ValidationException.class, ex -> {
                    ValidationViolation violation = ex.getViolations().get(0);
                    assertThat(violation.code()).isEqualTo(ViolationCodes.DUPLICATE);
                    assertThat(violation.path()).isEqualTo("/displayName");
                    assertThat(ex.getMessage()).doesNotContain("super-secret-token");
                });
        assertThat(secretStore.stored).isEmpty();
    }

    @Test
    void unknownConstraintIsNotMaskedAsDuplicate() {
        DataIntegrityViolationException unknown = new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"some_unexpected_constraint\"");
        configRepository.failNextSave = unknown;
        assertThatThrownBy(() -> service.create(command("name", "secret")))
                .isSameAs(unknown);
        // секрет всё равно не осиротел
        assertThat(secretStore.stored).isEmpty();
    }

    @Test
    void updateOverLimitRejectedBeforeSecretReplacement() {
        ExternalAdapterConfigEntity created = service.create(command("original", "secret-one"));
        assertThatThrownBy(() -> service.update(created.getId(),
                new ExternalAdapterConfigService.UpdateCommand("y".repeat(161), null, "secret-two",
                        null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).code()).isEqualTo(ViolationCodes.MAX_LENGTH));
        // старый секрет не заменён и не удалён, новый не записан
        assertThat(configRepository.rows.get(created.getId()).getSecretRef()).isEqualTo("mem://1");
        assertThat(secretStore.stored).containsExactly("mem://1");
    }

    @Test
    void updateKnownDuplicateBecomesDuplicateViolation() {
        ExternalAdapterConfigEntity created = service.create(command("original", "secret-one"));
        configRepository.failNextSave = new DataIntegrityViolationException(
                "duplicate key value violates unique constraint \"uq_external_adapter_name\"");
        assertThatThrownBy(() -> service.update(created.getId(),
                new ExternalAdapterConfigService.UpdateCommand("renamed", null, null,
                        null, null, null, null)))
                .isInstanceOfSatisfying(ValidationException.class, ex ->
                        assertThat(ex.getViolations().get(0).code()).isEqualTo(ViolationCodes.DUPLICATE));
    }

    private record TestConfig(
            ExternalGateCompletionMode completionMode,
            Duration timeout,
            Duration pollInterval
    ) implements ExternalGateProviderPort.ProviderConfig {
    }

    private static final class FakeSecretStore implements SecretStorePort {
        private final Map<String, byte[]> secrets = new HashMap<>();
        private final List<String> stored = new ArrayList<>();
        private int seq;

        @Override
        public String store(byte[] value) {
            String ref = "mem://" + (++seq);
            secrets.put(ref, value);
            stored.add(ref);
            return ref;
        }

        @Override
        public byte[] resolve(String reference) {
            return secrets.get(reference);
        }

        @Override
        public void delete(String reference) {
            secrets.remove(reference);
            stored.remove(reference);
        }
    }

    private static final class FakeConfigRepository implements ExternalAdapterConfigRepository {
        private final Map<String, ExternalAdapterConfigEntity> rows = new HashMap<>();
        private DataIntegrityViolationException failNextSave;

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
            if (failNextSave != null) {
                DataIntegrityViolationException failure = failNextSave;
                failNextSave = null;
                throw failure;
            }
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

        @Override
        public void markSecretDeletedAndFinalize(String id) {
        }

        @Override
        public List<ExternalAdapterConfigEntity> findPendingSecretCleanup() {
            return List.of();
        }
    }
}
