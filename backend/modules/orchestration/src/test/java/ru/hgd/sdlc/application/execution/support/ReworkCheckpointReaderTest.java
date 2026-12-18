package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReworkCheckpointReaderTest {
    @TempDir Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JsonPayloads json = new JsonPayloads(objectMapper);
    private final ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
    private final ExecutionAuditEventRepository auditEvents = mock(ExecutionAuditEventRepository.class);
    private final RunRepositoryRepository repositories = mock(RunRepositoryRepository.class);
    private final UUID runId = UUID.randomUUID();
    private final UUID executionId = UUID.randomUUID();

    @Test
    void freezesExistingCheckpointJsonWithRepositorySelectionOrderAndNoWorkspace() {
        var run = run();
        String primaryRef = ref("zeta");
        String secondaryRef = ref("alpha");
        stubTarget(primaryRef);
        String payload = """
                {"repositories":[
                    {"alias":"alpha","pre_attempt_sha":"secondary","checkpoint_ref":"%s"},
                    {"alias":"zeta","pre_attempt_sha":"primary","checkpoint_ref":"%s"}
                ]}
                """.formatted(secondaryRef, primaryRef);
        when(auditEvents.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                runId, List.of("checkpoint_created", "checkpoint_loaded"), List.of(executionId))).thenReturn(List.of(
                audit("checkpoint_created", executionId, payload),
                audit("checkpoint_loaded", executionId, payload)));
        String oldCheckpointJson = """
                {"executionId":"%s","version":4,"targetNodeId":"prepare","preAttemptSha":"primary",\
                "checkpointRef":"%s","repositories":[{"alias":"zeta","commitSha":"primary","checkpointRef":"%s",\
                "projectRoot":"%s"},{"alias":"alpha","commitSha":"secondary","checkpointRef":"%s",\
                "projectRoot":"%s"}]}
                """.formatted(executionId, primaryRef, primaryRef, tempDir.resolve("offline/zeta"),
                secondaryRef, tempDir.resolve("offline/alpha")).strip();

        coreContext().run(context -> {
            assertThat(context).hasSingleBean(ReworkCheckpointReader.class);
            var evidence = context.getBean(ReworkCheckpointReader.class).freeze(run, "prepare");

            assertThat(evidence.checkpoint()).isEqualTo(objectMapper.readValue(oldCheckpointJson, RevisitCheckpoint.class));
            assertThat(objectMapper.writeValueAsString(evidence.checkpoint())).isEqualTo(oldCheckpointJson);
            assertThat(evidence.targetAgentSessionId()).isEqualTo("target-session");
            assertThat(evidence.runSessionId()).isEqualTo("run-session");
            assertThat(Files.exists(tempDir.resolve("offline"))).isFalse();
        });
    }

    @Test
    void rejectsChangedCheckpointAuditForTheSelectedAttempt() {
        var run = run();
        String primaryRef = ref("zeta");
        stubTarget(primaryRef);
        String payload = """
                {"repositories":[{"alias":"zeta","pre_attempt_sha":"primary","checkpoint_ref":"%s"}]}
                """.formatted(primaryRef);
        when(auditEvents.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                runId, List.of("checkpoint_created", "checkpoint_loaded"), List.of(executionId))).thenReturn(List.of(
                audit("checkpoint_created", executionId, payload),
                audit("checkpoint_loaded", executionId, payload.replace("\"primary\"", "\"changed\""))));

        coreContext().run(context ->
                assertThatThrownBy(() -> context.getBean(ReworkCheckpointReader.class).freeze(run, "prepare"))
                        .isInstanceOf(ConflictException.class)
                        .hasMessage("Checkpoint audit changed for target execution"));
    }

    private ApplicationContextRunner coreContext() {
        return new ApplicationContextRunner()
                .withUserConfiguration(ReworkCheckpointReader.class, CurrentRunLineService.class,
                        RunRepositoryWorkspaceService.class)
                .withBean(JsonPayloads.class, () -> json)
                .withBean(WorkspaceRootProvider.class, () -> () -> fail("A stored run root should take precedence"))
                .withBean(ExecutionNodeExecutionRepository.class, () -> executions)
                .withBean(ExecutionAuditEventRepository.class, () -> auditEvents)
                .withBean(RunRepositoryRepository.class, () -> repositories);
    }

    private RunEntity run() {
        when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of(
                RunRepositoryEntity.builder().alias("zeta").selectionOrder(0).build(),
                RunRepositoryEntity.builder().alias("alpha").selectionOrder(1).build()));
        return RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").runSessionId("run-session")
                .workspaceRoot("  " + tempDir.resolve("root/../offline") + "  ").build();
    }

    private void stubTarget(String primaryRef) {
        var attempt = NodeExecutionEntity.builder().id(executionId).runId(runId).nodeId("prepare")
                .status(NodeExecutionStatus.SUCCEEDED).currentLine(true).attemptNo(3).resourceVersion(4)
                .preAttemptSha("primary").checkpointRef(primaryRef).agentSessionId("target-session").build();
        when(executions.findFirstByRunIdAndNodeIdAndCurrentLineTrueAndStatusOrderByAttemptNoDesc(
                runId, "prepare", NodeExecutionStatus.SUCCEEDED)).thenReturn(Optional.of(attempt));
    }

    private String ref(String alias) {
        return "refs/hgdlc/checkpoints/" + runId + "/prepare/" + alias + "/attempt-" + executionId;
    }

    private AuditEventEntity audit(String event, UUID attemptId, String payload) {
        return AuditEventEntity.builder().eventType(event).nodeExecutionId(attemptId).payloadJson(payload).build();
    }
}
