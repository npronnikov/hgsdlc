package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.*;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.*;
import ru.hgd.sdlc.domain.externalgate.*;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ExternalAdapterConfigCompletionTest {
    private RunExternalGateBindingRepository bindings;
    private ExternalGateProperties properties;
    private ExternalAdapterConfigService service;
    private FakeRepo repo;
    private ExternalGateProviderPort.ProviderConfig providerConfig;
    private final ExternalHttpTransportPort transport = mock(ExternalHttpTransportPort.class);

    @BeforeEach
    void setUp() {
        properties = new ExternalGateProperties();
        repo = new FakeRepo();
        ExternalGateProviderPort provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        providerConfig = mock(ExternalGateProviderPort.ProviderConfig.class);
        when(providerConfig.requestParameters()).thenReturn(List.of(
                new ru.hgd.sdlc.application.externalgate.model.RequestParameter("RETURN_URL", "${gate.callback_url}",
                        ru.hgd.sdlc.application.externalgate.model.RequestParameter.Location.BODY)));
        when(provider.parseAndValidate(anyString())).thenReturn(providerConfig);
        bindings = mock(RunExternalGateBindingRepository.class);
        service = new ExternalAdapterConfigService(repo, bindings,
                new ExternalGateProviderRegistry(List.of(provider)), transport,
                new SecretStorePort() {
                    public String store(byte[] value) { return "mem://secret"; }
                    public byte[] resolve(String ref) { return new byte[0]; }
                    public void delete(String ref) { }
                }, new ExternalGateCallbackTokenService(), properties);
    }

    private ExternalAdapterConfigService.CreateCommand command(ExternalGateCompletionMode mode) {
        return new ExternalAdapterConfigService.CreateCommand(UUID.randomUUID(), "jenkins", "Jenkins",
                "connection: {}", "outbound-secret", true, mode, null);
    }

    @Test
    void connectionCheckDistinguishesRedirectedMetadataFromLoginPage() {
        var adapter = service.create(command(ExternalGateCompletionMode.POLLING));
        when(transport.execute(any(), eq(properties.getHttpTimeout())))
                .thenReturn(new ExternalGateProviderPort.ExternalGateHttpResponse(
                        200, Map.of(), "<html>Sign in</html>", "/login", false))
                .thenReturn(new ExternalGateProviderPort.ExternalGateHttpResponse(
                        200, Map.of(), "{\"name\":\"catalog\"}", "/job/catalog/api/json", false));
        var login = service.testConnection(adapter.getId());
        assertThat(login.ok()).isFalse();
        assertThat(login.code()).isEqualTo("UNEXPECTED_RESPONSE");
        var metadata = service.testConnection(adapter.getId());
        assertThat(metadata.ok()).isTrue();
        assertThat(metadata.jobInfo()).isEqualTo("catalog");
    }

    @Test
    void activeBindingPreventsModeChangeButAllowsTimingChanges() {
        var adapter = service.create(command(ExternalGateCompletionMode.POLLING));
        when(bindings.existsByAdapterIdAndActiveRun(adapter.getId())).thenReturn(true);
        assertThatThrownBy(() -> service.update(adapter.getId(), new ExternalAdapterConfigService.UpdateCommand(
                null, null, null, null, ExternalGateCompletionMode.CALLBACK, null)))
                .isInstanceOf(ru.hgd.sdlc.domain.shared.ConflictException.class);
        var updated = service.update(adapter.getId(), new ExternalAdapterConfigService.UpdateCommand(
                null, null, null, null, null, 3600));
        assertThat(updated.getCompletionTimeoutSeconds()).isEqualTo(3600);
    }

    @Test
    void createRequiresExplicitCompletionMode() {
        assertThatThrownBy(() -> service.create(command(null)))
                .isInstanceOf(ValidationException.class).hasMessageContaining("completion_mode");
        assertThat(repo.rows).isEmpty();
    }

    @Test
    void callbackTokenIsOnlyReturnedAtIssuanceAndDisableRequiresDelete() {
        properties.setPublicBaseUrl("https://example.test");
        var created = service.createWithToken(command(ExternalGateCompletionMode.CALLBACK));
        var row = created.adapter();
        assertThat(created.callbackTokenOnce()).startsWith("hgdcb_");
        assertThat(row.getCallbackTokenHash()).hasSize(64)
                .isNotEqualTo(created.callbackTokenOnce());
        String issuedHash = row.getCallbackTokenHash();
        assertThat(row.getCallbackTokenIssuedAt()).isNotNull();

        assertThatThrownBy(() -> service.updateWithToken(row.getId(),
                new ExternalAdapterConfigService.UpdateCommand(
                        null, null, null, ExternalAdapterStatus.DISABLED, null, null)))
                .isInstanceOf(ValidationException.class).hasMessageContaining("DELETE");
        var edited = service.updateWithToken(row.getId(), new ExternalAdapterConfigService.UpdateCommand(
                "Renamed", null, null, null, null, null));
        assertThat(edited.callbackTokenOnce()).isNull();
        assertThat(edited.adapter().getCallbackTokenHash()).isEqualTo(issuedHash);
        assertThat(edited.adapter().getId()).isEqualTo(row.getId());
        var enabled = service.updateWithToken(row.getId(), new ExternalAdapterConfigService.UpdateCommand(
                null, null, null, ExternalAdapterStatus.ACTIVE, null, null));
        assertThat(enabled.callbackTokenOnce()).isNull();
        assertThat(enabled.adapter().getCallbackTokenHash()).isEqualTo(issuedHash);
    }

    @Test
    void switchingModeClearsAndReissuesTokenWhileRotationInvalidatesOldToken() {
        properties.setPublicBaseUrl("https://example.test");
        var created = service.createWithToken(command(ExternalGateCompletionMode.CALLBACK));
        String id = created.adapter().getId();
        service.update(id, new ExternalAdapterConfigService.UpdateCommand(null, null, null, null,
                ExternalGateCompletionMode.POLLING, null));
        assertThat(repo.rows.get(id).getCallbackTokenHash()).isNull();
        var switched = service.updateWithToken(id, new ExternalAdapterConfigService.UpdateCommand(null, null, null,
                null, ExternalGateCompletionMode.CALLBACK, null));
        assertThat(switched.callbackTokenOnce()).isNotEqualTo(created.callbackTokenOnce());
        var rotated = service.rotateCallbackToken(id);
        assertThat(rotated.callbackTokenOnce()).isNotEqualTo(switched.callbackTokenOnce());
        var tokens = new ExternalGateCallbackTokenService();
        assertThat(tokens.matches("Bearer " + switched.callbackTokenOnce(), rotated.adapter().getCallbackTokenHash()))
                .isFalse();
        assertThat(tokens.matches("Bearer " + rotated.callbackTokenOnce(), rotated.adapter().getCallbackTokenHash()))
                .isTrue();
    }

    @Test
    void callbackNeedsPublicBaseUrlAndTimeoutRangeIsValidated() {
        assertThatThrownBy(() -> service.create(command(ExternalGateCompletionMode.CALLBACK)))
                .isInstanceOf(ValidationException.class).hasMessageContaining("HGSDLC_EXTERNAL_GATE_CALLBACK_BASE_URL");
        assertThatThrownBy(() -> service.create(new ExternalAdapterConfigService.CreateCommand(
                UUID.randomUUID(), "jenkins", "Bad", "connection: {}", "secret", true,
                ExternalGateCompletionMode.POLLING, 10)))
                .isInstanceOf(ValidationException.class).hasMessageContaining("completion_timeout_seconds");
    }

    @Test
    void callbackCannotBeSavedWithoutExplicitUrlParameter() {
        properties.setPublicBaseUrl("https://example.test");
        when(providerConfig.requestParameters()).thenReturn(List.of());
        assertThatThrownBy(() -> service.create(command(ExternalGateCompletionMode.CALLBACK)))
                .hasMessageContaining("CALLBACK_PARAMETER_REQUIRED");
        assertThat(repo.rows).isEmpty();
        var polling = service.create(command(ExternalGateCompletionMode.POLLING));
        assertThatThrownBy(() -> service.update(polling.getId(), new ExternalAdapterConfigService.UpdateCommand(
                null, "changed: {}", null, null, ExternalGateCompletionMode.CALLBACK, null)))
                .hasMessageContaining("CALLBACK_PARAMETER_REQUIRED");
        assertThat(polling.getConfigYaml()).isEqualTo("connection: {}");
        assertThat(polling.getCompletionMode()).isEqualTo(ExternalGateCompletionMode.POLLING);
    }

    private static final class FakeRepo implements ExternalAdapterConfigRepository {
        private final Map<String, ExternalAdapterConfigEntity> rows = new HashMap<>();
        public List<ExternalAdapterConfigEntity> findByProjectId(UUID id) { return List.copyOf(rows.values()); }
        public List<ExternalAdapterConfigEntity> findActiveByProjectIdAndProviderType(UUID id, String type) {
            return List.of();
        }
        public Optional<ExternalAdapterConfigEntity> findById(String id) { return Optional.ofNullable(rows.get(id)); }
        public Optional<ExternalAdapterConfigEntity> lockById(String id) { return findById(id); }
        public ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity row) {
            rows.put(row.getId(), row);
            return row;
        }
        public void deleteById(String id) { rows.remove(id); }
        public Optional<ExternalAdapterStatus> findStatusById(String id) {
            return findById(id).map(ExternalAdapterConfigEntity::getStatus);
        }
    }
}
