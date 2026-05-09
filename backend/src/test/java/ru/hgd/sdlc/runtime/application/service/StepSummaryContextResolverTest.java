package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class StepSummaryContextResolverTest {

    @Test
    void picksLatestSucceededAttemptPerNode() {
        UUID runId = UUID.randomUUID();
        ExecutionNodeExecutionRepository repository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        StepSummaryContextResolver resolver = new StepSummaryContextResolver(repository, new ObjectMapper());

        FlowModel flow = FlowModel.builder()
                .nodes(List.of(
                        NodeModel.builder().id("ai_review").build(),
                        NodeModel.builder().id("ai_plan").build()
                ))
                .build();

        NodeExecutionEntity reviewExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai_review")
                .nodeKind("ai")
                .attemptNo(2)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .stepSummaryJson("""
                        {"verdict":"rework","rework_instruction":"Fix tests"}
                        """)
                .build();
        NodeExecutionEntity planExecution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai_plan")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .stepSummaryJson("""
                        {"actions":["plan drafted"]}
                        """)
                .build();

        Mockito.when(repository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "ai_review", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.of(reviewExecution));
        Mockito.when(repository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "ai_plan", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.of(planExecution));

        Map<String, Object> model = resolver.resolve(runId, flow);

        @SuppressWarnings("unchecked")
        Map<String, Object> step = (Map<String, Object>) model.get("step");
        @SuppressWarnings("unchecked")
        Map<String, Object> review = (Map<String, Object>) step.get("ai_review");
        @SuppressWarnings("unchecked")
        Map<String, Object> plan = (Map<String, Object>) step.get("ai_plan");

        Assertions.assertEquals("rework", review.get("verdict"));
        Assertions.assertEquals("Fix tests", review.get("rework_instruction"));
        Assertions.assertEquals(List.of("plan drafted"), plan.get("actions"));
    }

    @Test
    void skipsMissingOrInvalidStepSummary() {
        UUID runId = UUID.randomUUID();
        ExecutionNodeExecutionRepository repository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        StepSummaryContextResolver resolver = new StepSummaryContextResolver(repository, new ObjectMapper());

        FlowModel flow = FlowModel.builder()
                .nodes(List.of(
                        NodeModel.builder().id("ai_review").build(),
                        NodeModel.builder().id("ai_plan").build()
                ))
                .build();

        NodeExecutionEntity invalidSummary = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("ai_review")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .stepSummaryJson("not-json")
                .build();

        Mockito.when(repository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "ai_review", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.of(invalidSummary));
        Mockito.when(repository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId, "ai_plan", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(Optional.empty());

        Map<String, Object> model = resolver.resolve(runId, flow);
        @SuppressWarnings("unchecked")
        Map<String, Object> step = (Map<String, Object>) model.get("step");

        Assertions.assertTrue(step.isEmpty());
    }
}
