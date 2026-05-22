package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.support.MultirepoFlowPathService;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.Set;

class MultirepoFlowPathServiceTest {
    private final MultirepoFlowPathService service = new MultirepoFlowPathService();

    @Test
    void extractsFlowAliasesFromProjectScopedPaths() {
        FlowModel flow = multirepoFlow(
                PathRequirement.builder().path("backend:src/**/*.java").scope("project").required(true).build(),
                PathRequirement.builder().path("frontend:dist/app.js").scope("project").required(true).build(),
                ExecutionContextEntry.builder().path("docs:openapi.yaml").scope("project").type("artifact_ref").required(true).build()
        );

        Assertions.assertEquals(
                Set.of("backend", "frontend", "docs"),
                service.extractProjectPathAliases(flow)
        );
    }

    @Test
    void normalizesFlowAliasesToSelectedRepositoryAliases() {
        FlowModel flow = multirepoFlow(
                PathRequirement.builder().path("backend:src/App.java").scope("project").required(true).build(),
                null,
                null
        );
        Map<String, String> mapping = Map.of("backend", "api");

        service.applyAliasMappingAndNormalizeSnapshot(flow, mapping);

        Assertions.assertEquals("api/src/App.java", flow.getNodes().getFirst().getExpectedMutations().getFirst().getPath());
    }

    @Test
    void requiresMappingWhenAliasSetsDiffer() {
        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.validateAliasMapping(
                Set.of("backend"),
                Set.of("api"),
                Map.of()
        ));

        Assertions.assertEquals("repository alias mapping is required when selected repository aliases differ from flow aliases", ex.getMessage());
    }

    @Test
    void acceptsExtraSelectedAliasesAsContextOnlyRepositories() {
        Assertions.assertDoesNotThrow(() -> service.validateAliasMapping(
                Set.of("backend"),
                Set.of("api", "docs"),
                Map.of("backend", "api")
        ));
    }

    @Test
    void acceptsEmptyMappingWhenFlowAliasesAreSelectedWithExtraContextRepositories() {
        Assertions.assertDoesNotThrow(() -> service.validateAliasMapping(
                Set.of("backend"),
                Set.of("backend", "docs"),
                Map.of()
        ));
    }

    private FlowModel multirepoFlow(
            PathRequirement expectedMutation,
            PathRequirement producedArtifact,
            ExecutionContextEntry executionContext
    ) {
        NodeModel node = NodeModel.builder()
                .id("ai")
                .type("ai")
                .executionContext(executionContext == null ? List.of() : List.of(executionContext))
                .expectedMutations(expectedMutation == null ? List.of() : List.of(expectedMutation))
                .producedArtifacts(producedArtifact == null ? List.of() : List.of(producedArtifact))
                .build();
        return FlowModel.builder()
                .multirepository(true)
                .nodes(List.of(node))
                .build();
    }
}
