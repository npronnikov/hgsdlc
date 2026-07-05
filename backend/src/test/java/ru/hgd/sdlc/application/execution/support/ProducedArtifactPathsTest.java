package ru.hgd.sdlc.application.execution.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;

class ProducedArtifactPathsTest {

    private GateDecisionPolicyService gateDecisionPolicyService;
    private ProducedArtifactPaths producedArtifactPaths;

    @BeforeEach
    void setUp() {
        ExecutionNodeExecutionRepository nodeExecutionRepository =
                Mockito.mock(ExecutionNodeExecutionRepository.class);
        gateDecisionPolicyService = new GateDecisionPolicyService(new ObjectMapper(), nodeExecutionRepository);
        producedArtifactPaths = new ProducedArtifactPaths(gateDecisionPolicyService);
    }

    @Test
    void declaredForRun_unionsProducedPathsAcrossNodes() {
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(
                        NodeModel.builder()
                                .id("node-a")
                                .nodeKind("ai")
                                .producedArtifacts(List.of(PathRequirement.builder()
                                        .path("src/demo/Sample.java")
                                        .scope("project")
                                        .required(true)
                                        .build()))
                                .build(),
                        NodeModel.builder()
                                .id("node-b")
                                .nodeKind("ai")
                                .producedArtifacts(List.of(PathRequirement.builder()
                                        .path("docs/notes.md")
                                        .scope("project")
                                        .required(true)
                                        .build()))
                                .build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .createdAt(Instant.now())
                .flowSnapshotJson(toJson(flowModel))
                .build();

        Set<String> paths = producedArtifactPaths.declaredForRun(run);

        assertThat(paths).contains("src/demo/Sample.java", "docs/notes.md");
        assertThat(paths).hasSize(2);
    }

    @Test
    void declaredForRun_mapsRunScopedPathsUnderHgsdlcNodesDirectory() {
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder()
                        .id("propose")
                        .nodeKind("ai")
                        .producedArtifacts(List.of(PathRequirement.builder()
                                .path("proposal-summary.md")
                                .scope("run")
                                .required(true)
                                .build()))
                        .build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .createdAt(Instant.now())
                .flowSnapshotJson(toJson(flowModel))
                .build();

        Set<String> paths = producedArtifactPaths.declaredForRun(run);

        assertThat(paths).containsExactly(".hgsdlc/nodes/propose/proposal-summary.md");
    }

    @Test
    void declaredForRun_normalizesBackslashesAndLeadingDotSlash() {
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder()
                        .id("node-a")
                        .nodeKind("ai")
                        .producedArtifacts(List.of(PathRequirement.builder()
                                .path("./src\\demo\\Sample.java")
                                .scope("project")
                                .required(true)
                                .build()))
                        .build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .createdAt(Instant.now())
                .flowSnapshotJson(toJson(flowModel))
                .build();

        Set<String> paths = producedArtifactPaths.declaredForRun(run);

        assertThat(paths).containsExactly("src/demo/Sample.java");
    }

    @Test
    void declaredForRun_returnsEmptySetWhenNoNodesDeclareProducedArtifacts() {
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder().id("node-a").nodeKind("ai").build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .createdAt(Instant.now())
                .flowSnapshotJson(toJson(flowModel))
                .build();

        Set<String> paths = producedArtifactPaths.declaredForRun(run);

        assertThat(paths).isEmpty();
    }

    private static String toJson(FlowModel flowModel) {
        try {
            return new ObjectMapper().writeValueAsString(flowModel);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
