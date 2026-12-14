package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateBindingService;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Late binding: 0 адаптеров → ошибка запуска, 1 → AUTO_SINGLE-снапшот,
 * >1 без выбора → CHOICE_REQUIRED, явный выбор → USER_SELECTED с проверками.
 */
class ExternalGateBindingServiceTest {

    private ExternalAdapterConfigRepository configRepository;
    private RunExternalGateBindingRepository bindingRepository;
    private ExternalGateBindingService service;

    private final UUID runId = UUID.randomUUID();
    private final UUID teamId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();

    private static final String FLOW_SNAPSHOT = """
            {
              "id": "f", "version": "1.0", "title": "t",
              "start_node_id": "N2NGate", "failure_node_id": "term",
              "nodes": [
                {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                 "adapter": {"type": "jenkins"},
                 "on_success": {"transition": "term"},
                 "on_rework": {"transition": "term", "max_loop_count": 1,
                               "keep_changes": false, "session_policy": "new_session"},
                 "on_timeout": {"transition": "term"}},
                {"id": "term", "title": "t2", "type": "terminal", "execution_context": []}
              ]
            }
            """;

    @BeforeEach
    void setUp() {
        configRepository = mock(ExternalAdapterConfigRepository.class);
        bindingRepository = mock(RunExternalGateBindingRepository.class);
        var runRepository = mock(ExecutionRunRepository.class);
        var projectRepository = mock(ProjectRepository.class);
        service = new ExternalGateBindingService(configRepository, bindingRepository, runRepository, mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService.class));
        when(bindingRepository.findByRunIdAndNodeId(any(), any())).thenReturn(Optional.empty());

        ru.hgd.sdlc.domain.execution.RunEntity run = new ru.hgd.sdlc.domain.execution.RunEntity();
        run.setId(runId);
        run.setProjectId(projectId);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        ru.hgd.sdlc.domain.project.Project project = new ru.hgd.sdlc.domain.project.Project();
        org.springframework.test.util.ReflectionTestUtils.setField(project, "teamId", teamId);
        when(projectRepository.findById(projectId)).thenReturn(Optional.of(project));
    }

    private FlowModel flow() throws Exception {
        return new ObjectMapper().readValue(FLOW_SNAPSHOT, FlowModel.class);
    }

    private ExternalAdapterConfigEntity adapter(String id, ExternalAdapterStatus status) {
        return adapter(id, status, "jenkins");
    }

    private ExternalAdapterConfigEntity adapter(String id, ExternalAdapterStatus status, String providerType) {
        return ExternalAdapterConfigEntity.builder()
                .id(id).projectId(projectId).providerType(providerType).displayName(id)
                .configYaml("connection: {}").configSha256("sha-" + id)
                .secretRef("mem://" + id).status(status)
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    @Test
    void noActiveAdaptersFailsLaunchWithExplicitCode() {
        when(configRepository.findActiveByProjectIdAndProviderType(projectId, "jenkins")).thenReturn(List.of());
        assertThatThrownBy(() -> service.bindForRun(runId, flow()))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("EXTERNAL_ADAPTER_MISSING");
    }

    @Test
    void singleActiveAdapterBindsImmutableSnapshot() throws Exception {
        ExternalAdapterConfigEntity adapter = adapter("jenkins@team", ExternalAdapterStatus.ACTIVE);
        when(configRepository.findActiveByProjectIdAndProviderType(projectId, "jenkins")).thenReturn(List.of(adapter));
        when(configRepository.lockById(adapter.getId())).thenReturn(Optional.of(adapter));

        service.bindForRun(runId, flow());

        ArgumentCaptor<RunExternalGateBindingEntity> captor =
                ArgumentCaptor.forClass(RunExternalGateBindingEntity.class);
        verify(bindingRepository).save(captor.capture());
        RunExternalGateBindingEntity binding = captor.getValue();
        assertThat(binding.getAdapterId()).isEqualTo("jenkins@team");
        assertThat(binding.getConfigYaml()).isEqualTo("connection: {}");
        assertThat(binding.getConfigSha256()).isEqualTo("sha-jenkins@team");
        assertThat(binding.getBindingSource()).isEqualTo("AUTO_SINGLE");
        assertThat(binding.getCompletionMode()).isEqualTo(adapter.getCompletionMode());
        assertThat(binding.getCompletionTimeoutSeconds()).isEqualTo(adapter.getCompletionTimeoutSeconds());
        assertThat(binding.getPollIntervalSeconds()).isEqualTo(adapter.getPollIntervalSeconds());
    }

    @Test
    void multipleActiveAdaptersWithoutChoiceFail() {
        when(configRepository.findActiveByProjectIdAndProviderType(projectId, "jenkins")).thenReturn(List.of(
                adapter("jenkins@one", ExternalAdapterStatus.ACTIVE),
                adapter("jenkins@two", ExternalAdapterStatus.ACTIVE)));
        assertThatThrownBy(() -> service.bindForRun(runId, flow()))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("EXTERNAL_ADAPTER_CHOICE_REQUIRED");
    }

    @Test
    void explicitChoiceBindsUserSelected() throws Exception {
        ExternalAdapterConfigEntity chosen = adapter("jenkins@two", ExternalAdapterStatus.ACTIVE);
        when(configRepository.findById("jenkins@two")).thenReturn(Optional.of(chosen));
        when(configRepository.lockById("jenkins@two")).thenReturn(Optional.of(chosen));

        service.bindForRun(runId, flow(), Map.of("N2NGate", "jenkins@two"));

        ArgumentCaptor<RunExternalGateBindingEntity> captor =
                ArgumentCaptor.forClass(RunExternalGateBindingEntity.class);
        verify(bindingRepository).save(captor.capture());
        assertThat(captor.getValue().getAdapterId()).isEqualTo("jenkins@two");
        assertThat(captor.getValue().getBindingSource()).isEqualTo("USER_SELECTED");
    }

    @Test
    void deletedAdapterCannotBeSelectedForNewRun() throws Exception {
        ExternalAdapterConfigEntity deleted = adapter("jenkins@old", ExternalAdapterStatus.ACTIVE);
        deleted.setDeletedAt(Instant.now());
        when(configRepository.findById(deleted.getId())).thenReturn(Optional.of(deleted));
        assertThatThrownBy(() -> service.bindForRun(runId, flow(), Map.of("N2NGate", deleted.getId())))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("EXTERNAL_ADAPTER_CHOICE_INVALID");
        verify(bindingRepository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void explicitChoiceIsRejectedForWrongTypeOrInactiveAdapter() {
        when(configRepository.findById("gitlab@x")).thenReturn(Optional.of(
                adapter("gitlab@x", ExternalAdapterStatus.ACTIVE, "gitlab")));
        assertThatThrownBy(() -> service.bindForRun(runId, flow(), Map.of("N2NGate", "gitlab@x")))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("EXTERNAL_ADAPTER_CHOICE_INVALID");

        when(configRepository.findById("jenkins@disabled")).thenReturn(Optional.of(
                adapter("jenkins@disabled", ExternalAdapterStatus.DISABLED)));
        assertThatThrownBy(() -> service.bindForRun(runId, flow(), Map.of("N2NGate", "jenkins@disabled")))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("not ACTIVE");
    }

    @Test
    void explicitChoiceFromAnotherTeamIsRejected() throws Exception {
        when(configRepository.findById("jenkins@other")).thenReturn(Optional.of(
                adapter("jenkins@other", ExternalAdapterStatus.ACTIVE)));
        org.springframework.test.util.ReflectionTestUtils.setField(
                configRepository.findById("jenkins@other").orElseThrow(), "projectId", UUID.randomUUID());
        assertThatThrownBy(() -> service.bindForRun(runId, flow(), Map.of("N2NGate", "jenkins@other")))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("belongs to another project");
    }

    @Test
    void explicitChoiceFromAnotherProjectInSameTeamIsRejected() throws Exception {
        ExternalAdapterConfigEntity otherProject = adapter("jenkins@other", ExternalAdapterStatus.ACTIVE);
        otherProject.setProjectId(UUID.randomUUID());
        when(configRepository.findById(otherProject.getId())).thenReturn(Optional.of(otherProject));

        assertThatThrownBy(() -> service.bindForRun(runId, flow(), Map.of("N2NGate", otherProject.getId())))
                .isInstanceOf(ValidationException.class)
                .hasMessageContaining("EXTERNAL_ADAPTER_CHOICE_INVALID");
    }

    @Test
    void existingBindingIsNotRebound() throws Exception {
        when(bindingRepository.findByRunIdAndNodeId(runId, "N2NGate")).thenReturn(Optional.of(
                RunExternalGateBindingEntity.builder().build()));
        service.bindForRun(runId, flow());
        verify(bindingRepository, org.mockito.Mockito.never()).save(any());
    }
}
