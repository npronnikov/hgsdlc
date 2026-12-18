package ru.hgd.sdlc.project;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.service.AiInstructionEnvVarScanner;
import ru.hgd.sdlc.application.project.service.ProductOwnerFlowEligibility;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProductOwnerFlowEligibilityTest {
    private static final String FLOW_YAML = "id: flow\nversion: '1.0'\n";
    private final WorkflowRepository workflows = mock(WorkflowRepository.class);
    private final FlowYamlParser parser = mock(FlowYamlParser.class);
    private final SettingsService settings = mock(SettingsService.class);
    private final AiInstructionEnvVarScanner scanner = new AiInstructionEnvVarScanner();
    private final FlowModel model = FlowModel.builder().id("flow").version("1.0").canonicalName("flow@1.0")
            .nodes(List.of(NodeModel.builder().id("ai").nodeKind("ai").instruction("Implement the feature.").build()))
            .build();
    private final FlowVersion flow = FlowVersion.builder().canonicalName("flow@1.0")
            .status(FlowStatus.PUBLISHED).lifecycleStatus(FlowLifecycleStatus.ACTIVE)
            .codingAgent("codex").flowYaml(FLOW_YAML).checksum(ChecksumUtil.sha256(FLOW_YAML)).build();
    private final ProductOwnerFlowEligibility eligibility = new ProductOwnerFlowEligibility(
            workflows, Optional.empty(), parser, settings, scanner);

    @BeforeEach
    void setUp() {
        when(workflows.findFirstByCanonicalName("flow@1.0")).thenReturn(Optional.of(flow));
        var runtime = mock(SettingsService.RuntimeSettings.class);
        when(runtime.codingAgent()).thenReturn("codex");
        when(settings.getRuntimeSettings()).thenReturn(runtime);
        when(parser.parse(FLOW_YAML)).thenReturn(model);
    }

    @Test
    void acceptsPublishedCompatibleSingleRepositoryFlowWithoutRequiredEnv() {
        assertThat(eligibility.requireLaunchable("flow@1.0")).isSameAs(model);
        verify(parser).parse(FLOW_YAML);
    }

    @Test
    void rejectsMultirepositoryFlow() {
        model.setMultirepository(true);
        assertThatThrownBy(() -> eligibility.requireLaunchable("flow@1.0"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("Multirepository");
    }

    @Test
    void rejectsFlowWithRequiredEnvironmentVariables() {
        model.getNodes().getFirst().setInstruction("Use ${env.TOKEN}.");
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
        verifyNoInteractions(parser);
    }

    @Test
    void rejectsFlowWithChangedStoredContent() {
        flow.setFlowYaml(FLOW_YAML + "title: Changed\n");

        assertThatThrownBy(() -> eligibility.requireLaunchable("flow@1.0"))
                .isInstanceOf(ValidationException.class).hasMessageContaining("checksum")
                .hasMessageContaining("flow@1.0");
        verifyNoInteractions(parser);
    }
}
