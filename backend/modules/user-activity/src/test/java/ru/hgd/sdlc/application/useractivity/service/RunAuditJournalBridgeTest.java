package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.useractivity.service.ComponentAvailabilityTracker.ComponentKind;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class RunAuditJournalBridgeTest {

    private static final UUID RUN_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID PROJECT_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private static final UUID ATTEMPT_ID = UUID.fromString("44444444-4444-4444-4444-444444444444");

    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ComponentAvailabilityTracker tracker = mock(DefaultComponentAvailabilityTracker.class);
    private final RunAuditJournalBridge bridge = new RunAuditJournalBridge(recorder, runs, new ObjectMapper(), users);

    private static AuditEventEntity audit(String type, ActorType actor, String actorId, String payload) {
        return AuditEventEntity.builder().id(UUID.randomUUID()).runId(RUN_ID).eventType(type).actorType(actor)
                .actorId(actorId).payloadJson(payload).build();
    }

    private static AuditEventEntity agentTurn(String payload) {
        return audit("agent_invocation_finished", ActorType.AGENT, "claude-code", payload);
    }

    private static AuditEventEntity gateOutcome(String type, String payload) {
        return AuditEventEntity.builder().id(UUID.randomUUID()).runId(RUN_ID).nodeExecutionId(ATTEMPT_ID)
                .eventType(type).actorType(ActorType.SYSTEM).actorId("runtime").payloadJson(payload).build();
    }

    @SuppressWarnings("unchecked")
    private RunAuditJournalBridge trackingBridge(ExternalGateExecutionRepository... gates) {
        ObjectProvider<ExternalGateExecutionRepository> gateProvider = mock(ObjectProvider.class);
        if (gates.length > 0) {
            when(gateProvider.getIfAvailable()).thenReturn(gates[0]);
        }
        ObjectProvider<ComponentAvailabilityTracker> trackerProvider = mock(ObjectProvider.class);
        when(trackerProvider.getIfAvailable()).thenReturn(tracker);
        return new RunAuditJournalBridge(recorder, runs, new ObjectMapper(), users, gateProvider, trackerProvider);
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
    void invocationStartSessionAndFinishBelongToTheSameAgent() {
        bridge.forward(audit("agent_invocation_started", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"node_model\":\"qwen\",\"turn_no\":2,\"coding_agent\":\"claude\"}"));
        bridge.forward(audit("agent_session_selected", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"requested_model\":\"qwen\",\"effective_model\":\"qwen\",\"coding_agent\":\"claude\"}"));
        bridge.forward(audit("agent_invocation_finished", ActorType.AGENT, "claude",
                "{\"node_id\":\"ai\",\"status\":\"ok\",\"turn_no\":2,\"coding_agent\":\"claude\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(3)).record(events.capture());
        // начало и выбор сессии пишет платформа, конец — сам агент: в журнале все три относятся к агенту
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getOnBehalfOf).containsOnly("agent:claude");
        assertThat(events.getAllValues().get(0).getDetails())
                .containsEntry("coding_agent", "claude").containsEntry("turn_no", "2");
        assertThat(events.getAllValues().get(1).getDetails()).containsEntry("node_id", "ai");
        assertThat(events.getAllValues().get(2).getDetails()).containsEntry("coding_agent", "claude");
    }

    @Test
    void invocationFinishedWithAnErrorIsAFailure() {
        bridge.forward(audit("agent_invocation_finished", ActorType.AGENT, "claude",
                "{\"node_id\":\"ai\",\"status\":\"failed\",\"turn_no\":1,"
                        + "\"error_code\":\"ACP_TIMEOUT\",\"error_message\":\"agent timed out\"}"));

        UserActivityRecord event = recorded();
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("ACP_TIMEOUT");
        assertThat(event.getErrorMessage()).isEqualTo("agent timed out");
    }

    @Test
    void publicationStepsNameTheRepositoryTheyTookPlaceIn() {
        bridge.forward(audit("publish_commit_succeeded", ActorType.SYSTEM, "runtime",
                "{\"publish_commit_sha\":\"a1b2c3\",\"repository_alias\":\"main\"}"));
        bridge.forward(audit("publish_push_succeeded", ActorType.SYSTEM, "runtime",
                "{\"work_branch\":\"run/42\",\"repositories\":[\"main\",\"docs\"]}"));
        bridge.forward(audit("publish_pr_succeeded", ActorType.SYSTEM, "runtime",
                "{\"pr_url\":\"https://git.example/merge_requests/7\",\"pr_number\":7,\"repository_alias\":\"docs\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(3)).record(events.capture());
        assertThat(events.getAllValues().get(0).getDetails())
                .containsEntry("repository_alias", "main").containsEntry("publish_commit_sha", "a1b2c3");
        assertThat(events.getAllValues().get(1).getDetails()).containsEntry("repositories", List.of("main", "docs"));
        assertThat(events.getAllValues().get(2).getDetails()).containsEntry("repository_alias", "docs");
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
    void cancellationCarriesTheCommentLeftWithTheStopRequest() {
        bridge.forward(audit("run_cancelled", ActorType.SYSTEM, "worker-1",
                "{\"from_status\":\"stopping\",\"comment\":\"wrong branch\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder).record(events.capture());
        assertThat(events.getValue().getAction()).isEqualTo("run.cancelled");
        assertThat(events.getValue().getDetails()).containsEntry("from_status", "stopping")
                .containsEntry("comment", "wrong branch");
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

    @Test
    void runCreationIsCarriedOnlyForALaunchSourceWithoutItsOwnCapturePoint() {
        bridge.forward(audit("run_created", ActorType.HUMAN, "admin", "{\"launch_source\":\"product_ui\"}"));
        bridge.forward(audit("run_created", ActorType.HUMAN, "system", "{\"launch_source\":\"schedule\"}"));
        bridge.forward(audit("run_created", ActorType.HUMAN, "api-client", "{\"launch_source\":\"external_api\"}"));
        verify(recorder, never()).record(any());

        bridge.forward(audit("run_created", ActorType.HUMAN, "system", "{\"launch_source\":\"benchmark\"}"));

        assertThat(recorded().getAction()).isEqualTo("run.created");
        assertThat(recorded().getDetails()).containsEntry("launch_source", "benchmark");
    }

    @Test
    void transitionToTheFailureHandlerIsAFailureWithTheFailedNode() {
        bridge.forward(audit("transition_applied", ActorType.SYSTEM, "runtime",
                "{\"transition\":\"implicit_failure\",\"target_node_id\":\"done\","
                        + "\"error_code\":\"COMMAND_EXECUTION_FAILED\",\"error_message\":\"exit 1\","
                        + "\"failed_node_id\":\"build\"}"));

        UserActivityRecord event = recorded();
        assertThat(event.getAction()).isEqualTo("run.stage_changed");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("COMMAND_EXECUTION_FAILED");
        assertThat(event.getDetails()).containsEntry("failed_node_id", "build");
    }

    @Test
    void agentTimeoutOpensUnavailabilityAndTheNextFinishedTurnClosesIt() {
        RunAuditJournalBridge tracking = trackingBridge();
        when(runs.findById(RUN_ID)).thenReturn(Optional.of(RunEntity.builder().id(RUN_ID).projectId(PROJECT_ID).build()));

        tracking.forward(agentTurn("{\"node_id\":\"ai\",\"coding_agent\":\"claude-code\",\"status\":\"failed\","
                + "\"turn_no\":1,\"error_code\":\"ACP_TIMEOUT\",\"error_message\":\"ACP call timed out\"}"));
        tracking.forward(agentTurn("{\"node_id\":\"ai\",\"coding_agent\":\"claude-code\",\"status\":\"failed\","
                + "\"turn_no\":1,\"error_code\":\"ACP_PROCESS_TERMINATED\",\"error_message\":\"gone\"}"));
        tracking.forward(agentTurn("{\"node_id\":\"ai\",\"coding_agent\":\"claude-code\",\"status\":\"ok\","
                + "\"turn_no\":2,\"stop_reason\":\"end_turn\"}"));

        verify(tracker).failed(ComponentKind.CODING_AGENT, "claude-code", PROJECT_ID, "ACP_TIMEOUT", "ACP call timed out");
        // событие журнала не изменилось: агент — по-прежнему событие агента
        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(3)).record(events.capture());
        assertThat(events.getAllValues()).extracting(UserActivityRecord::getType)
                .containsOnly(UserActivityType.AGENT_EVENT);
    }

    @Test
    void agentAnswerThatIsNotAnOutageCountsAsAvailability() {
        RunAuditJournalBridge tracking = trackingBridge();

        // отказ по делу: агент ответил, действие не разрешено
        tracking.forward(agentTurn("{\"node_id\":\"ai\",\"coding_agent\":\"claude-code\",\"status\":\"failed\","
                + "\"error_code\":\"ACP_PATH_DENIED\",\"error_message\":\"outside workspace\"}"));
        verify(tracker).succeeded(ComponentKind.CODING_AGENT, "claude-code", null);
        verify(tracker, never()).failed(any(), any(), any(), any(), any());

        // отказ без кода — тоже ответ агента
        tracking.forward(agentTurn("{\"node_id\":\"ai\",\"coding_agent\":\"claude-code\",\"status\":\"failed\"}"));
        verify(tracker, times(2)).succeeded(ComponentKind.CODING_AGENT, "claude-code", null);

        // отменённый вызов прервала платформа: о доступности агента он не говорит
        tracking.forward(agentTurn("{\"node_id\":\"ai\",\"coding_agent\":\"claude-code\",\"status\":\"cancelled\"}"));
        verify(tracker, times(2)).succeeded(any(), any(), any());
    }

    @Test
    void externalGateAdapterIsNamedByTheGateExecutionOfTheAttempt() {
        ExternalGateExecutionRepository gates = mock(ExternalGateExecutionRepository.class);
        ExternalGateExecutionEntity gate = ExternalGateExecutionEntity.builder()
                .id(UUID.randomUUID()).adapterId("jenkins-build").build();
        when(gates.findByNodeExecutionId(ATTEMPT_ID)).thenReturn(Optional.of(gate));
        RunAuditJournalBridge tracking = trackingBridge(gates);
        when(runs.findById(RUN_ID)).thenReturn(Optional.of(RunEntity.builder().id(RUN_ID).projectId(PROJECT_ID).build()));

        tracking.forward(gateOutcome("external_gate_technical_failure",
                "{\"error_code\":\"PROVIDER_UNAVAILABLE\",\"error_message\":\"Jenkins unavailable (HTTP 503)\"}"));
        tracking.forward(gateOutcome("external_gate_delivery_unknown",
                "{\"external_gate_id\":\"e1\",\"reason\":\"request timed out\"}"));
        // отказ по делу (учётные данные отклонены) и ожидание до срока — адаптер отвечает
        tracking.forward(gateOutcome("external_gate_technical_failure",
                "{\"error_code\":\"AUTH_FAILURE\",\"error_message\":\"401\"}"));
        tracking.forward(gateOutcome("external_gate_technical_failure", "{}"));
        tracking.forward(gateOutcome("external_gate_resolved",
                "{\"external_gate_id\":\"e1\",\"route\":\"on_success\"}"));

        verify(tracker).failed(ComponentKind.EXTERNAL_GATE_ADAPTER, "jenkins-build", PROJECT_ID, "PROVIDER_UNAVAILABLE",
                "Jenkins unavailable (HTTP 503)");
        verify(tracker).failed(ComponentKind.EXTERNAL_GATE_ADAPTER, "jenkins-build", PROJECT_ID, "DELIVERY_UNKNOWN",
                "request timed out");
        verify(tracker, times(3)).succeeded(ComponentKind.EXTERNAL_GATE_ADAPTER, "jenkins-build", PROJECT_ID);
    }

    @Test
    void gateWhoseAdapterIsUnknownIsJournaledButNotTracked() {
        ExternalGateExecutionRepository gates = mock(ExternalGateExecutionRepository.class);
        when(gates.findByNodeExecutionId(ATTEMPT_ID)).thenThrow(new IllegalStateException("catalog down"));
        RunAuditJournalBridge tracking = trackingBridge(gates);

        tracking.forward(gateOutcome("external_gate_resolved", "{\"external_gate_id\":\"e1\"}"));

        // ошибка справочника не стоит на пути события журнала
        assertThat(recorded().getAction()).isEqualTo("gate.external_resolved");
        verifyNoInteractions(tracker);
    }

    @Test
    void ordinaryTransitionStaysASuccess() {
        bridge.forward(audit("transition_applied", ActorType.SYSTEM, "runtime",
                "{\"transition\":\"on_success\",\"target_node_id\":\"review\"}"));

        assertThat(recorded().getResult()).isEqualTo(ActivityResult.SUCCESS);
    }

    @Test
    void missingTokenAccountingAndExternalGateDecisionsReachTheJournal() {
        bridge.forward(audit("token_usage_unavailable", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"coding_agent\":\"claude\",\"turn_no\":1,\"source\":\"unavailable\"}"));
        bridge.forward(audit("token_usage_capture_failed", ActorType.SYSTEM, "runtime", "{\"coding_agent\":\"claude\"}"));
        bridge.forward(audit("external_gate_resolved", ActorType.SYSTEM, "runtime",
                "{\"external_gate_id\":\"e1\",\"route\":\"on_success\",\"resolution_source\":\"callback\","
                        + "\"reason_code\":\"ok\"}"));
        bridge.forward(audit("external_gate_timed_out", ActorType.SYSTEM, "runtime", "{\"external_gate_id\":\"e1\"}"));
        bridge.forward(audit("transition_not_found", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"requested_route\":\"on_fire\"}"));

        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(5)).record(captor.capture());
        List<UserActivityRecord> events = captor.getAllValues();
        assertThat(events.get(0).getType()).isEqualTo(UserActivityType.AGENT_EVENT);
        assertThat(events.get(0).getAction()).isEqualTo("agent.token_usage_unavailable");
        assertThat(events.get(0).getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(events.get(1).getAction()).isEqualTo("agent.token_usage_capture_failed");
        assertThat(events.get(1).getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(events.get(2).getType()).isEqualTo(UserActivityType.GATE_EVENT);
        assertThat(events.get(2).getAction()).isEqualTo("gate.external_resolved");
        assertThat(events.get(2).getDetails()).containsEntry("route", "on_success").containsEntry("resolution_source", "callback");
        assertThat(events.get(3).getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(events.get(4).getType()).isEqualTo(UserActivityType.AGENT_EVENT);
        assertThat(events.get(4).getAction()).isEqualTo("agent.action_unmatched");
        assertThat(events.get(4).getResult()).isEqualTo(ActivityResult.FAILURE);
    }

    @Test
    void continuationRequestedAfterAFailureIsAFailureWithItsCode() {
        bridge.forward(audit("ai_retry_continuation_requested", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"ai\",\"turn_no\":1,\"continuation_no\":1,"
                        + "\"error_code\":\"TRANSITION_NOT_FOUND\",\"error_message\":\"route on_fire is not declared\"}"));

        UserActivityRecord event = recorded();
        assertThat(event.getAction()).isEqualTo("agent.retry_continuation_requested");
        // событие несёт код ошибки: успех с кодом ошибки в записи неотличим
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getErrorCode()).isEqualTo("TRANSITION_NOT_FOUND");
        assertThat(event.getErrorMessage()).isEqualTo("route on_fire is not declared");
        assertThat(event.getUserId()).isEqualTo("system");
    }

    @Test
    void humanActorIsJournaledByLoginEvenWhenTheAuditNamesTheAccount() {
        UUID accountId = UUID.randomUUID();
        when(users.findById(accountId)).thenReturn(Optional.of(User.builder().id(accountId).username("po")
                .displayName("Product Owner").enabled(true).globalRole(GlobalRole.ADMIN).build()));

        // ответ на уточнение пишет в аудит идентификатор учётной записи, а не логин
        bridge.forward(audit("gate_input_submitted", ActorType.HUMAN, accountId.toString(),
                "{\"comment\":\"done\"}"));
        bridge.forward(audit("run_cancelled", ActorType.HUMAN, "alice", "{\"from_status\":\"RUNNING\"}"));

        ArgumentCaptor<UserActivityRecord> events = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, org.mockito.Mockito.times(2)).record(events.capture());
        assertThat(events.getAllValues().get(0).getUserId()).isEqualTo("po");
        assertThat(events.getAllValues().get(0).getDetails()).containsEntry("actor_id", "po");
        // логин уже есть в событии — учётную запись по нему не ищут
        assertThat(events.getAllValues().get(1).getUserId()).isEqualTo("alice");
        verify(users).findById(accountId);
        verifyNoMoreInteractions(users);
    }

    @Test
    void unknownAccountIsKeptByItsIdentifier() {
        UUID accountId = UUID.randomUUID();
        when(users.findById(accountId)).thenReturn(Optional.empty());

        bridge.forward(audit("gate_input_submitted", ActorType.HUMAN, accountId.toString(), "{}"));

        assertThat(recorded().getUserId()).isEqualTo(accountId.toString());
    }

    @Test
    void cancelledNodeCarriesTheNodeAndACrashedRunCarriesTheNodeAndCode() {
        bridge.forward(audit("node_execution_cancelled", ActorType.SYSTEM, "runtime",
                "{\"node_id\":\"build\",\"node_kind\":\"command\",\"reason\":\"run cancelled\"}"));
        bridge.forward(audit("run_crashed", ActorType.SYSTEM, "runtime",
                "{\"previous_run_status\":\"running\",\"current_node_id\":\"build\",\"error_code\":\"RUNTIME_CRASHED\"}"));

        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(2)).record(captor.capture());
        assertThat(captor.getAllValues().get(0).getDetails())
                .containsEntry("node_id", "build").containsEntry("node_kind", "command");
        assertThat(captor.getAllValues().get(1).getDetails()).containsEntry("current_node_id", "build");
        assertThat(captor.getAllValues().get(1).getErrorCode()).isEqualTo("RUNTIME_CRASHED");
    }
}
