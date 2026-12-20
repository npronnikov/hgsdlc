package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentModelCatalogCommands;
import ru.hgd.sdlc.application.settings.command.UpdateRuntimeSettingsCommand;
import ru.hgd.sdlc.application.settings.port.out.CatalogPublicationStateStore;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.settings.SystemSetting;
import ru.hgd.sdlc.domain.shared.ValidationException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AcpCapacitySettingsTest {
    final Map<String, SystemSetting> data = new HashMap<>();
    final SettingsRepository repository = mock(SettingsRepository.class);
    final SettingsService service;

    AcpCapacitySettingsTest() {
        when(repository.findById(anyString())).thenAnswer(call -> Optional.ofNullable(data.get(call.getArgument(0))));
        when(repository.findAll()).thenAnswer(call -> new ArrayList<>(data.values()));
        when(repository.save(any())).thenAnswer(call -> {
            SystemSetting setting = call.getArgument(0);
            data.put(setting.getSettingKey(), setting);
            return setting;
        });
        service = service("standalone", event -> {}, mock(CodingAgentModelCatalogCommands.class));
    }

    private SettingsService service(String role, ApplicationEventPublisher events, CodingAgentModelCatalogCommands catalog) {
        var normalizer = new SettingsNormalizer();
        var templates = new AgentTemplateLoader();
        var store = new SystemSettingStore(repository, normalizer, templates,
                new AgentWorkspaceSettings(repository, normalizer, templates), new SettingsWriteOperations(repository, repository, event -> {}));
        var catalogGuard = new CatalogDestinationChangeGuard(mock(CatalogPublicationStateStore.class));
        return new SettingsService(store, new RuntimeSettingsAssembler(store, normalizer, templates,
                mock(ScmProviderConfigService.class), events, catalogGuard, catalog, role),
                mock(PublishModeAvailabilityService.class));
    }

    UpdateRuntimeSettingsCommand limits(Integer total, Integer assistant, Integer benchmark) {
        return new UpdateRuntimeSettingsCommand(null, null, null, null, total, assistant, benchmark,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, "test");
    }

    @Test
    void combinedValidationUsesUnchangedFieldsAndRejectsBeforeWritingAnything() {
        assertEquals(new AcpCapacityLimits(4, 2, 1), service.getAcpCapacityLimits());
        service.updateRuntimeSettings(limits(20, 2, 6));
        assertEquals(new AcpCapacityLimits(20, 2, 6), service.getAcpCapacityLimits());
        clearInvocations(repository);
        assertThrows(ValidationException.class, () -> service.updateRuntimeSettings(limits(8, null, null)));
        assertThrows(ValidationException.class, () -> service.updateRuntimeSettings(limits(null, 14, null)));
        assertThrows(ValidationException.class, () -> service.updateRuntimeSettings(limits(null, null, -1)));
        assertThrows(ValidationException.class, () -> service.updateRuntimeSettings(limits(null, null, 65)));
        verify(repository, never()).save(any());
        assertEquals(new AcpCapacityLimits(20, 2, 6), service.getAcpCapacityLimits());
        service.updateRuntimeSettings(limits(1, 0, 0));
        assertEquals(new AcpCapacityLimits(1, 0, 0), service.getAcpCapacityLimits());
    }

    @Test
    void publishesRuntimeSettingsImmediatelyOnlyOnTheApiRole() {
        var catalog = mock(CodingAgentModelCatalogCommands.class);
        var apiEvents = mock(ApplicationEventPublisher.class);
        var api = service("api", apiEvents, catalog);
        api.updateRuntimeSettings(limits(6, 2, 1));
        verify(apiEvents).publishEvent(new RuntimeSettingsUpdatedEvent(false, new AcpCapacityLimits(6, 2, 1)));
        assertEquals(new AcpCapacityLimits(6, 2, 1), api.getAcpCapacityLimits());

        var localEvents = mock(ApplicationEventPublisher.class);
        var local = service("standalone", localEvents, catalog);
        local.updateRuntimeSettings(limits(8, 2, 1));
        verify(localEvents, never()).publishEvent(any(RuntimeSettingsUpdatedEvent.class));
        assertEquals(new AcpCapacityLimits(8, 2, 1), local.getAcpCapacityLimits());
        verifyNoInteractions(catalog);
    }

    @Test
    void incompatibleLegacySettingsDisableBenchmarkWithoutRewritingOtherLimits() {
        data.put(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY, SystemSetting.builder()
                .settingKey(SettingsService.ACP_MAX_LIVE_PROCESSES_KEY).settingValue("2").build());
        assertEquals(new AcpCapacityLimits(2, 2, 0), service.getAcpCapacityLimits());
        verify(repository, never()).save(any());
        service.updateRuntimeSettings(limits(4, 2, 1));
        assertEquals(1, service.getRuntimeSettings().benchmarkMaxSessions());
    }
}
