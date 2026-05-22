package ru.hgd.sdlc.application.execution;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;

import java.util.List;
import java.util.Map;

class ExecutionTraceBuilderTest {

    private final ExecutionTraceBuilder builder = new ExecutionTraceBuilder();

    @Test
    void agentInvocationStartedPayloadUsesExplicitNodeModel() {
        NodeModel node = NodeModel.builder()
                .id("draft")
                .model("o4-mini")
                .build();

        Map<String, Object> payload = builder.agentInvocationStartedPayload(
                node,
                "checksum",
                "/tmp/workdir",
                "new_session",
                null,
                null,
                null
        );

        Assertions.assertEquals("o4-mini", payload.get("node_model"));
    }

    @Test
    void agentInvocationStartedPayloadUsesDefaultWhenNodeModelMissing() {
        NodeModel node = NodeModel.builder()
                .id("draft")
                .model(null)
                .build();

        Map<String, Object> payload = builder.agentInvocationStartedPayload(
                node,
                "checksum",
                "/tmp/workdir",
                "new_session",
                null,
                null,
                null
        );

        Assertions.assertEquals("default", payload.get("node_model"));
    }

    @Test
    void agentInvocationStartedPayloadOmitsLegacyShellCommand() {
        NodeModel node = NodeModel.builder()
                .id("draft")
                .model("o4-mini")
                .build();

        Map<String, Object> payload = builder.agentInvocationStartedPayload(
                node,
                "checksum",
                "/tmp/workdir",
                "new_session",
                null,
                null,
                null
        );

        Assertions.assertFalse(payload.containsKey("command"));
    }

    @Test
    void agentInvocationStartedPayloadIncludesMcpRefs() {
        NodeModel node = NodeModel.builder()
                .id("draft")
                .mcpRefs(List.of("gitverse"))
                .build();

        Map<String, Object> payload = builder.agentInvocationStartedPayload(
                node,
                "checksum",
                "/tmp/workdir",
                "new_session",
                null,
                null,
                null
        );

        Assertions.assertEquals(List.of("gitverse"), payload.get("mcp_refs"));
    }
}
