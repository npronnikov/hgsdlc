package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunAuditJournalBridgeTest {

    private static final UUID RUN_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PROJECT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final RunAuditJournalBridge bridge = new RunAuditJournalBridge(recorder, runs, new ObjectMapper());

    private static AuditEventEntity audit(String type, ActorType actor, String actorId, String payload) {
        return AuditEventEntity.builder().id(UUID.randomUUID()).runId(RUN_ID).eventType(type).actorType(actor)
                .actorId(actorId).payloadJson(payload).build();
    }

    private UserActivityRecord recorded() {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(captor.capture());
        return captor.getValue();
    }

    @Test
    void onlySelectedAuditEventsAreHandled() {
        assertThat(bridge.handles("run_failed")).isTrue();
        assertThat(bridge.handles("gate_opened")).isTrue();
        assertThat(bridge.handles("publish_failed")).isTrue();
        assertThat(bridge.handles("prompt_package_built")).isFalse();
        assertThat(bridge.handles("node_log")).isFalse();
        assertThat(bridge.handles(null)).isFalse();
    }

    @Test
    void runFailureBecomesSystemEventWithReasonProjectAndFlow() {
        when(runs.findById(RUN_ID)).thenReturn(Optional.of(RunEntity.builder().id(RUN_ID).projectId(PROJECT_ID)
                .flowCanonicalName("release-pipeline").build()));

        bridge.forward(audit("run_failed", ActorType.SYSTEM, "runtime",
                "{\"error_code\":\"E_EXEC\",\"error_message\":\"agent exited 137\",\"stdout\":\"secret output\"}"));

        UserActivityRecord event = recorded();
        assertThat(event.getType()).isEqualTo(UserActivityType.RUN_EVENT);
        assertThat(event.getAction()).isEqualTo("run.failed");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("E_EXEC");
        assertThat(event.getErrorMessage()).isEqualTo("agent exited 137");
        assertThat(event.getUserId()).isEqualTo("system");
        assertThat(event.getOnBehalfOf()).isEqualTo("system");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(RUN_ID.toString());
        assertThat(event.getEntityTitle()).isEqualTo("release-pipeline");
        assertThat(event.getProjectId()).isEqualTo(PROJECT_ID);
        // содержимое запуска в журнал не уходит — только ключи действия
        assertThat(event.getDetails().toString()).doesNotContain("secret output");
    }

    @Test
    void stageAndNodeTranslationsAreNamedByTheirMeaning() {
        bridge.forward(audit("transition_applied", ActorType.SYSTEM, "runtime",
                "{\"transition\":\"next\",\"target_node_id\":\"build\"}"));
        bridge.forward(audit("node_execution_started", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"build\",\"node_kind\":\"COMMAND\",\"attempt_no\":2}"));
        bridge.forward(audit("node_execution_failed", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"build\",\"error_code\":\"X\",\"error_message\":\"boom\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, org.mockito.Mockito.times(3)).record(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getAction)
                .containsExactly("run.stage_changed", "run.node_started", "run.node_failed");
        assertThat(events.getAllValues().get(0).getDetails()).containsEntry("target_node_id", "build")
                .containsEntry("transition", "next");
        assertThat(events.getAllValues().get(2).getResult()).isEqualTo(ActivityResult.FAILURE);
    }

    @Test
    void agentInvocationCarriesModelAndTokensButNotTheAgentOutput() {
        bridge.forward(audit("agent_invocation_started", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"node_model\":\"qwen\",\"rendered_prompt\":\"PROMPT TEXT\"}"));
        bridge.forward(audit("agent_invocation_finished", ActorType.AGENT, "codingAgent",
                "{\"node_id\":\"ai\",\"status\":\"completed\",\"stop_reason\":\"end_turn\",\"stdout\":\"OUTPUT\",\"stderr\":\"ERR\"}"));
        bridge.forward(audit("token_usage_captured", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"usage\":{\"input_tokens\":120,\"output_tokens\":40,\"total_tokens\":160}}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, org.mockito.Mockito.times(3)).record(events.capture());
        List<UserActivityRecord> all = events.getAllValues();
        assertThat(all).extracting(UserActivityRecord::getType).containsOnly(UserActivityType.AGENT_EVENT);
        assertThat(all.get(0).getAction()).isEqualTo("agent.invocation_started");
        assertThat(all.get(0).getDetails()).containsEntry("node_model", "qwen").doesNotContainKey("rendered_prompt");
        assertThat(all.get(1).getAction()).isEqualTo("agent.invocation_finished");
        assertThat(all.get(1).getOnBehalfOf()).isEqualTo("agent:codingAgent");
        assertThat(all.get(1).getDetails()).containsEntry("status", "completed").doesNotContainKeys("stdout", "stderr");
        assertThat(all.get(2).getAction()).isEqualTo("agent.token_usage");
        assertThat(all.get(2).getDetails()).containsEntry("usage",
                java.util.Map.of("input_tokens", "120", "output_tokens", "40", "total_tokens", "160"));
    }

    @Test
    void publicationEventsKeepOnlyReferences() {
        bridge.forward(audit("publish_pr_succeeded", ActorType.SYSTEM, "runtime",
                "{\"pr_url\":\"https://git.example/merge_requests/7\",\"pr_number\":7}"));
        bridge.forward(audit("publish_pr_group_merged", ActorType.SYSTEM, "runtime",
                "{\"repositories\":[{\"alias\":\"main\"},{\"alias\":\"ops\"}]}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, org.mockito.Mockito.times(2)).record(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getType)
                .containsOnly(UserActivityType.PUBLICATION_EVENT);
        assertThat(events.getAllValues().get(0).getAction()).isEqualTo("publication.pr_succeeded");
        assertThat(events.getAllValues().get(0).getDetails()).containsEntry("pr_number", "7")
                .containsEntry("outcome", "pull_request_created");
        assertThat(events.getAllValues().get(1).getDetails()).containsEntry("repositories", java.util.Map.of("count", 2));
    }

    @Test
    void gateOpeningAndHumanCancellationArePassedThrough() {
        bridge.forward(audit("gate_opened", ActorType.SYSTEM, "runtime", "{\"gate_kind\":\"HUMAN_APPROVAL\",\"assignee_role\":\"QA\"}"));
        bridge.forward(audit("run_cancelled", ActorType.HUMAN, "alice", "{\"from_status\":\"RUNNING\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, org.mockito.Mockito.times(2)).record(events.capture());
        UserActivityRecord gate = events.getAllValues().get(0);
        assertThat(gate.getType()).isEqualTo(UserActivityType.GATE_EVENT);
        assertThat(gate.getAction()).isEqualTo("gate.opened");
        assertThat(gate.getDetails()).containsEntry("gate_kind", "HUMAN_APPROVAL").containsEntry("assignee_role", "QA");
        // отмена: событие аудита подтверждает, что действие человека подействовало
        UserActivityRecord cancelled = events.getAllValues().get(1);
        assertThat(cancelled.getUserId()).isEqualTo("alice");
        assertThat(cancelled.getAction()).isEqualTo("run.cancelled");
        assertThat(cancelled.getDetails()).containsEntry("from_status", "RUNNING");
    }

    @Test
    void creationIsJournaledOnlyWhenNoUserRequestAlreadyRecordedIt() {
        bridge.forward(audit("run_created", ActorType.HUMAN, "alice", "{\"launch_source\":\"run_console\"}"));
        bridge.forward(audit("run_created", ActorType.SYSTEM, "runtime", "{\"launch_source\":\"schedule\"}"));
        bridge.forward(audit("run_created", ActorType.SYSTEM, "runtime", "{\"launch_source\":\"benchmark\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getValue().getAction()).isEqualTo("run.created");
        assertThat(events.getValue().getDetails()).containsEntry("launch_source", "benchmark");
    }

    @Test
    void unsupportedEventAndBridgeFailureNeverReachTheRun() {
        bridge.forward(audit("node_log", ActorType.SYSTEM, "runtime", "{\"line\":\"x\"}"));
        verify(recorder, never()).record(any());

        when(runs.findById(RUN_ID)).thenThrow(new IllegalStateException("db down"));
        assertThatCode(() -> bridge.forward(audit("run_started", ActorType.SYSTEM, "runtime", "{}")))
                .doesNotThrowAnyException();

        org.mockito.Mockito.doReturn(Optional.empty()).when(runs).findById(RUN_ID);
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down")).when(recorder).record(any());
        assertThatCode(() -> bridge.forward(audit("run_started", ActorType.SYSTEM, "runtime", "{}")))
                .doesNotThrowAnyException();
    }
}
