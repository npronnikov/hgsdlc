package ru.hgd.sdlc.project;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.project.service.ProductOwnerFlowEligibility;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductOwnerFlowEligibilityTest {
    private final WorkflowRepository workflows = mock(WorkflowRepository.class);
    private final LegacyRunPreparation content = mock(LegacyRunPreparation.class);
    private final FlowYamlParser parser = mock(FlowYamlParser.class);
    private final SettingsService settings = mock(SettingsService.class);
    private final AiInstructionEnvVarScanner scanner = mock(AiInstructionEnvVarScanner.class);
    private final FlowModel model = mock(FlowModel.class);
    private final ProductOwnerFlowEligibility eligibility = new ProductOwnerFlowEligibility(
            workflows, Optional.of(content), parser, settings, scanner);

    @BeforeEach
    void setUp() {
        FlowVersion flow = FlowVersion.builder().canonicalName("flow@1.0")
                .status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
                .codingAgent("codex").build();
        when(workflows.findFirstByCanonicalName("flow@1.0")).thenReturn(Optional.of(flow));
        var runtime = mock(SettingsService.RuntimeSettings.class);
        when(runtime.codingAgent()).thenReturn("codex");
        when(settings.getRuntimeSettings()).thenReturn(runtime);
        when(content.resolveFlowYaml(flow)).thenReturn("yaml");
        when(parser.parse("yaml")).thenReturn(model);
    }

    @Test
    void acceptsPublishedCompatibleSingleRepositoryFlowWithoutRequiredEnv() {
        assertThat(eligibility.requireLaunchable("flow@1.0")).isSameAs(model);
    }

    @Test
    void rejectsMultirepositoryFlow() {
        when(model.isMultirepositoryEnabled()).thenReturn(true);
        assertThatThrownBy(() -> eligibility.requireLaunchable("flow@1.0"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("Multirepository");
    }

    @Test
    void rejectsFlowWithRequiredEnvironmentVariables() {
        when(scanner.collectRequiredEnvVars(model)).thenReturn(Set.of("TOKEN"));
        assertThatThrownBy(() -> eligibility.requireLaunchable("flow@1.0"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("environment variables");
    }

    @Test
    void rejectsFlowForAnotherRuntimeAgent() {
        var runtime = mock(SettingsService.RuntimeSettings.class);
        when(runtime.codingAgent()).thenReturn("claude");
        when(settings.getRuntimeSettings()).thenReturn(runtime);
        assertThatThrownBy(() -> eligibility.requireLaunchable("flow@1.0"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("coding agent");
    }
}
