package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

import java.util.List;

class FlowSnapshotPathNormalizerTest {

    private final FlowSnapshotPathNormalizer normalizer = new FlowSnapshotPathNormalizer();

    @Test
    void singleRepositorySnapshotPrefixesProjectScopePaths() {
        NodeModel node = NodeModel.builder()
                .id("draft")
                .executionContext(List.of(
                        ExecutionContextEntry.builder()
                                .scope("project")
                                .path("docs/input.md")
                                .build(),
                        ExecutionContextEntry.builder()
                                .scope("run")
                                .path("notes/input.md")
                                .build()
                ))
                .producedArtifacts(List.of(
                        PathRequirement.builder()
                                .scope("project")
                                .path("openspec/changes/*/proposal.md")
                                .build()))
                .expectedMutations(List.of(
                        PathRequirement.builder()
                                .scope("project")
                                .path("./src\\main\\java\\App.java")
                                .build()))
                .build();
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(node))
                .build();

        normalizer.normalize(flowModel);

        Assertions.assertEquals("main/docs/input.md", node.getExecutionContext().getFirst().getPath());
        Assertions.assertEquals("notes/input.md", node.getExecutionContext().get(1).getPath());
        Assertions.assertEquals("main/openspec/changes/*/proposal.md", node.getProducedArtifacts().getFirst().getPath());
        Assertions.assertEquals("main/src/main/java/App.java", node.getExpectedMutations().getFirst().getPath());
    }

    @Test
    void singleRepositorySnapshotDoesNotDoublePrefixMain() {
        PathRequirement producedArtifact = PathRequirement.builder()
                .scope("project")
                .path("main/openspec/changes/*/proposal.md")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder()
                        .id("draft")
                        .producedArtifacts(List.of(producedArtifact))
                        .build()))
                .build();

        normalizer.normalize(flowModel);

        Assertions.assertEquals("main/openspec/changes/*/proposal.md", producedArtifact.getPath());
    }

    @Test
    void singleRepositorySnapshotUsesSelectedRepositoryAlias() {
        FlowModel flow = FlowModel.builder()
                .multirepository(false)
                .nodes(List.of(NodeModel.builder()
                        .id("ai")
                        .expectedMutations(List.of(PathRequirement.builder()
                                .scope("project")
                                .path("src/App.java")
                                .build()))
                        .build()))
                .build();

        normalizer.normalize(flow, "hgsdlc");

        Assertions.assertEquals(
                "hgsdlc/src/App.java",
                flow.getNodes().getFirst().getExpectedMutations().getFirst().getPath()
        );
    }

    @Test
    void singleRepositorySnapshotDoesNotDoublePrefixSelectedAlias() {
        PathRequirement producedArtifact = PathRequirement.builder()
                .scope("project")
                .path("hgsdlc/docs/input.md")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder()
                        .id("draft")
                        .producedArtifacts(List.of(producedArtifact))
                        .build()))
                .build();

        normalizer.normalize(flowModel, "hgsdlc");

        Assertions.assertEquals("hgsdlc/docs/input.md", producedArtifact.getPath());
    }

    @Test
    void singleRepositorySnapshotRewritesLegacyMainPrefixToSelectedAlias() {
        PathRequirement producedArtifact = PathRequirement.builder()
                .scope("project")
                .path("main/docs/input.md")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder()
                        .id("draft")
                        .producedArtifacts(List.of(producedArtifact))
                        .build()))
                .build();

        normalizer.normalize(flowModel, "hgsdlc");

        Assertions.assertEquals("hgsdlc/docs/input.md", producedArtifact.getPath());
    }

    @Test
    void multirepositorySnapshotKeepsWorkspaceRelativeProjectPaths() {
        PathRequirement producedArtifact = PathRequirement.builder()
                .scope("project")
                .path("services/api/openspec/proposal.md")
                .build();
        FlowModel flowModel = FlowModel.builder()
                .multirepository(true)
                .nodes(List.of(NodeModel.builder()
                        .id("draft")
                        .producedArtifacts(List.of(producedArtifact))
                        .build()))
                .build();

        normalizer.normalize(flowModel);

        Assertions.assertEquals("services/api/openspec/proposal.md", producedArtifact.getPath());
    }
}
