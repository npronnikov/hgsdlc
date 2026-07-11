package ru.hgd.sdlc.catalog;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.FlowSummaryResponse;
import ru.hgd.sdlc.adapters.rest.catalog.workflow.WorkflowRestMapper;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.util.List;

class FlowSummaryResponseTest {
    @Test
    void includesMultirepositoryFlagFromParsedFlowYaml() {
        FlowVersion version = FlowVersion.builder()
                .id(java.util.UUID.randomUUID())
                .flowId("flow-1")
                .version("1.0")
                .canonicalName("flow@1.0")
                .status(FlowStatus.PUBLISHED)
                .title("Flow")
                .description("Flow")
                .startNodeId("start")
                .flowYaml("multirepository: true")
                .codingAgent("qwen")
                .savedBy("test")
                .savedAt(Instant.parse("2026-07-11T00:00:00Z"))
                .build();
        FlowYamlParser parser = Mockito.mock(FlowYamlParser.class);
        Mockito.when(parser.parse(version.getFlowYaml())).thenReturn(FlowModel.builder()
                .multirepository(true)
                .nodes(List.of())
                .build());

        FlowSummaryResponse response = new WorkflowRestMapper().toFlowSummaryResponse(version, parser);

        Assertions.assertTrue(response.multirepository());
    }
}
