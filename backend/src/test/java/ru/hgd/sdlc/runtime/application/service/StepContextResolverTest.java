package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class StepContextResolverTest {

    @Test
    void perAttemptRunIncludesLatestSuccessfulSummaryOutsideCurrentLine() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").build();
        ExecutionNodeExecutionRepository repository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        NodeExecutionEntity excluded = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeId("writer").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED)
                .currentLine(false).stepSummaryJson("{\"value\":\"latest\"}").build();
        Mockito.when(repository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                runId, "writer", NodeExecutionStatus.SUCCEEDED)).thenReturn(Optional.of(excluded));
        FlowModel flow = FlowModel.builder().nodes(List.of(NodeModel.builder().id("writer").build())).build();

        Map<String, Object> context = new StepContextResolver(repository, new ObjectMapper()).resolve(run, flow);

        Assertions.assertEquals("latest", ((Map<?, ?>) ((Map<?, ?>) context.get("step")).get("writer")).get("value"));
    }

    @Test
    void picksLatestSucceededAttemptPerNode() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .targetBranch("main")
                .featureRequest("Implement feature")
                .createdBy("nick")
                .build();
        ExecutionNodeExecutionRepository repository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        StepContextResolver resolver = new StepContextResolver(repository, new ObjectMapper());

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

        Map<String, Object> model = resolver.resolve(run, flow);

        @SuppressWarnings("unchecked")
        Map<String, Object> step = (Map<String, Object>) model.get("step");
        @SuppressWarnings("unchecked")
        Map<String, Object> runModel = (Map<String, Object>) model.get("run");
        @SuppressWarnings("unchecked")
        Map<String, Object> review = (Map<String, Object>) step.get("ai_review");
        @SuppressWarnings("unchecked")
        Map<String, Object> plan = (Map<String, Object>) step.get("ai_plan");

        Assertions.assertEquals("rework", review.get("verdict"));
        Assertions.assertEquals("Fix tests", review.get("rework_instruction"));
        Assertions.assertEquals(List.of("plan drafted"), plan.get("actions"));
        Assertions.assertEquals(runId.toString(), runModel.get("id"));
        Assertions.assertEquals("flow/test@1.0", runModel.get("flow"));
        Assertions.assertEquals("main", runModel.get("target_branch"));
        Assertions.assertEquals("Implement feature", runModel.get("feature_request"));
        Assertions.assertEquals("nick", runModel.get("created_by"));
    }

    @Test
    void skipsMissingOrInvalidStepSummary() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .flowCanonicalName("flow/test@1.0")
                .targetBranch("main")
                .featureRequest("Implement feature")
                .createdBy("nick")
                .build();
        ExecutionNodeExecutionRepository repository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        StepContextResolver resolver = new StepContextResolver(repository, new ObjectMapper());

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

        Map<String, Object> model = resolver.resolve(run, flow);
        @SuppressWarnings("unchecked")
        Map<String, Object> step = (Map<String, Object>) model.get("step");
        @SuppressWarnings("unchecked")
        Map<String, Object> runModel = (Map<String, Object>) model.get("run");

        Assertions.assertTrue(step.isEmpty());
        Assertions.assertEquals(runId.toString(), runModel.get("id"));
    }

    @Test
    void includesEnvModelFromRunEnvironmentJson() {
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .flowCanonicalName("flow/test@1.0")
                .environmentJson("{\"ticket\":\"ABC-1\"}")
                .build();
        ExecutionNodeExecutionRepository repository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        StepContextResolver resolver = new StepContextResolver(repository, new ObjectMapper());

        Map<String, Object> model = resolver.resolve(run, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> env = (Map<String, Object>) model.get("env");

        Assertions.assertEquals("ABC-1", env.get("ticket"));
    }
}
