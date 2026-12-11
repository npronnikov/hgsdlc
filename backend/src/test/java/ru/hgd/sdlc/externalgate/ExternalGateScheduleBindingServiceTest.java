package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.externalgate.port.out.*;
import ru.hgd.sdlc.application.externalgate.service.*;
import ru.hgd.sdlc.domain.catalog.workflow.*;
import ru.hgd.sdlc.domain.externalgate.*;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalGateScheduleBindingServiceTest {
    private final UUID projectId = UUID.randomUUID();
    private ExternalAdapterConfigRepository adapters;
    private ExternalGateScheduleBindingService service;
    private FlowYamlParser parser;
    private FlowModel twoGates;

    @BeforeEach
    void setUp() throws Exception {
        adapters = mock(ExternalAdapterConfigRepository.class);
        WorkflowRepository flows = mock(WorkflowRepository.class);
        LegacyRunPreparation contents = mock(LegacyRunPreparation.class);
        parser = mock(FlowYamlParser.class);
        var version = FlowVersion.builder().canonicalName("flow@1").status(FlowStatus.PUBLISHED).build();
        when(flows.findFirstByCanonicalName("flow@1")).thenReturn(Optional.of(version));
        when(contents.resolveFlowYaml(version)).thenReturn("flow-yaml");
        twoGates = new ObjectMapper().readValue("""
                {"id":"f","version":"1.0","title":"t","start_node_id":"a","failure_node_id":"term",
                 "nodes":[
                   {"id":"a","title":"a","type":"external_gate","adapter":{"type":"jenkins"},"execution_context":[]},
                   {"id":"b","title":"b","type":"external_gate","adapter":{"type":"jenkins"},"execution_context":[]},
                   {"id":"term","title":"term","type":"terminal","execution_context":[]}
                 ]}
                """, FlowModel.class);
        when(parser.parse("flow-yaml")).thenReturn(twoGates);
        var binding = new ExternalGateBindingService(adapters,
                mock(RunExternalGateBindingRepository.class),
                mock(ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository.class),
                mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService.class));
        service = new ExternalGateScheduleBindingService(flows, Optional.of(contents), parser, binding);
    }

    private ExternalAdapterConfigEntity adapter(String id, UUID owner, ExternalAdapterStatus status) {
        return ExternalAdapterConfigEntity.builder().id(id).projectId(owner).providerType("jenkins")
                .displayName(id).status(status).build();
    }

    @Test
    void singleActiveAdapterIsPinnedForBothNodesAndSecondDoesNotChangeIt() {
        var first = adapter("jenkins@first", projectId, ExternalAdapterStatus.ACTIVE);
        when(adapters.findActiveByProjectIdAndProviderType(projectId, "jenkins"))
                .thenReturn(List.of(first));
        when(adapters.findById(first.getId())).thenReturn(Optional.of(first));
        Map<String, String> stored = service.resolve(projectId, "flow@1", Map.of());
        assertThat(stored).containsExactlyInAnyOrderEntriesOf(Map.of("a", first.getId(), "b", first.getId()));
        when(adapters.findActiveByProjectIdAndProviderType(projectId, "jenkins"))
                .thenReturn(List.of(first, adapter("jenkins@second", projectId, ExternalAdapterStatus.ACTIVE)));
        assertThat(service.validateStored(projectId, "flow@1", stored)).isEqualTo(stored);
    }

    @Test
    void twoNodesCanPinDifferentAdaptersAndForeignProjectIsRejected() {
        var first = adapter("jenkins@first", projectId, ExternalAdapterStatus.ACTIVE);
        var second = adapter("jenkins@second", projectId, ExternalAdapterStatus.ACTIVE);
        when(adapters.findById(first.getId())).thenReturn(Optional.of(first));
        when(adapters.findById(second.getId())).thenReturn(Optional.of(second));
        assertThat(service.resolve(projectId, "flow@1", Map.of("a", first.getId(), "b", second.getId())))
                .containsEntry("a", first.getId()).containsEntry("b", second.getId());
        second.setProjectId(UUID.randomUUID());
        assertThatThrownBy(() -> service.validateStored(projectId, "flow@1",
                Map.of("a", first.getId(), "b", second.getId())))
                .isInstanceOf(ExternalGateScheduleBindingService.BindingException.class)
                .satisfies(ex -> assertThat(((ExternalGateScheduleBindingService.BindingException) ex).getErrorCode())
                        .isEqualTo("EXTERNAL_ADAPTER_CHOICE_INVALID"));
    }

    @Test
    void changedNodeSetIsRejectedBeforeResolvingAdapters() {
        assertThatThrownBy(() -> service.validateStored(projectId, "flow@1", Map.of("a", "jenkins@first")))
                .isInstanceOf(ExternalGateScheduleBindingService.BindingException.class)
                .satisfies(ex -> assertThat(((ExternalGateScheduleBindingService.BindingException) ex).getErrorCode())
                        .isEqualTo("EXTERNAL_GATE_FLOW_CHANGED"));
        verify(adapters, never()).findById(any());
    }

    @Test
    void deletedPinnedAdapterStopsScheduledLaunchValidation() {
        var deleted = adapter("jenkins@old", projectId, ExternalAdapterStatus.DISABLED);
        deleted.setDeletedAt(java.time.Instant.now());
        when(adapters.findById(deleted.getId())).thenReturn(Optional.of(deleted));
        assertThatThrownBy(() -> service.validateStored(projectId, "flow@1",
                Map.of("a", deleted.getId(), "b", deleted.getId())))
                .isInstanceOf(ExternalGateScheduleBindingService.BindingException.class)
                .satisfies(ex -> assertThat(((ExternalGateScheduleBindingService.BindingException) ex).getErrorCode())
                        .isEqualTo("EXTERNAL_ADAPTER_CHOICE_INVALID"));
    }

    @Test
    void multipleActiveAdaptersRequireChoiceAtSaveTime() {
        when(adapters.findActiveByProjectIdAndProviderType(projectId, "jenkins"))
                .thenReturn(List.of(adapter("jenkins@a", projectId, ExternalAdapterStatus.ACTIVE),
                        adapter("jenkins@b", projectId, ExternalAdapterStatus.ACTIVE)));
        assertThatThrownBy(() -> service.resolve(projectId, "flow@1", Map.of()))
                .isInstanceOf(ExternalGateScheduleBindingService.BindingException.class)
                .hasMessageContaining("EXTERNAL_ADAPTER_CHOICE_REQUIRED");
    }
}
