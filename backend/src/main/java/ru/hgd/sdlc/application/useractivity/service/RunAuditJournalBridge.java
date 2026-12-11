package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Мост из аудита запуска в журнал действий. Платформа уже пишет аудит запуска — жизненный
 * цикл, гейты, вызовы агента, публикацию; выбранные его события здесь переводятся в общие
 * системные события журнала, чтобы расследование не прыгало между двумя хранилищами.
 * <p>
 * Переносятся факт и параметры, не содержимое: из полезной нагрузки аудита берутся только
 * ключи действия — вывод агента, тексты промптов и диффы не уходят. Создание запуска мост
 * переносит только для источников без своего события (benchmark): запрос человека, внешний API
 * и расписание уже записаны точкой захвата.
 */
@Service
public class RunAuditJournalBridge {

    private static final Logger log = LoggerFactory.getLogger(RunAuditJournalBridge.class);
    private static final String SYSTEM_ACTOR = "system";
    private static final String BENCHMARK_LAUNCH = "benchmark";
    private static final int MAX_LIST_ITEMS = 20;
    private static final int MAX_TEXT = 500;

    /** Тип события аудита → ключи полезной нагрузки, которые переносятся в детали. */
    private static final Map<String, List<String>> CARRIED_KEYS = Map.ofEntries(
            Map.entry("run_created", List.of("launch_source", "flow_canonical_name", "target_branch", "ai_session_mode", "publish_mode")),
            Map.entry("run_started", List.of()),
            Map.entry("run_queued", List.of("reason")),
            Map.entry("run_resumed", List.of("queued_reason")),
            Map.entry("run_completed", List.of("terminal_status")),
            Map.entry("run_failed", List.of("terminal_status", "error_code", "error_message")),
            Map.entry("run_crashed", List.of("previous_run_status", "current_node_id", "error_code", "reason")),
            Map.entry("run_cancelled", List.of("from_status")),
            Map.entry("transition_applied", List.of("transition", "target_node_id", "failed_node_id")),
            Map.entry("run_waiting_publish", List.of("publish_mode", "work_branch")),
            Map.entry("run_retry_requested", List.of("reason", "node_id", "previous_attempt_no")),
            Map.entry("run_crash_recovery_requested", List.of("previous_status", "resumed_node_id")),
            Map.entry("debug_continuation_committed", List.of("checkpoint_node_execution_id", "excluded_execution_ids")),
            Map.entry("node_execution_succeeded", List.of("node_id", "node_kind")),
            Map.entry("node_auto_retry_scheduled", List.of("node_id", "error_code", "attempts", "used_retries", "retry_no")),
            Map.entry("node_auto_retry_exhausted", List.of("node_id", "error_code", "attempts", "used_retries")),
            Map.entry("node_validation_failed", List.of("error_code", "error_message")),
            Map.entry("checkpoint_creation_failed", List.of("error_code", "error_message")),
            Map.entry("workspace_rollback_applied", List.of("target_node_id", "pre_attempt_sha")),
            Map.entry("failure_snapshot_push_result", List.of("alias", "outcome", "error_code")),
            Map.entry("node_execution_started", List.of("node_id", "node_kind", "attempt_no")),
            Map.entry("node_execution_failed", List.of("node_id", "node_kind", "error_code", "error_message")),
            Map.entry("node_execution_cancelled", List.of("node_id", "node_kind", "reason")),
            Map.entry("gate_opened", List.of("gate_kind", "assignee_role", "turn_no")),
            Map.entry("gate_approved", List.of("comment", "reviewed_artifact_version_ids", "decision_actor_type",
                    "decision_actor_id")),
            Map.entry("gate_rework_requested", List.of("mode", "comment", "session_policy_effective")),
            Map.entry("gate_input_submitted", List.of("comment")),
            Map.entry("gate_auto_skipped", List.of("node_id", "gate_kind", "allowed_roles")),
            Map.entry("gate_approve_commit_created", List.of("commit_sha")),
            Map.entry("external_gate_opened", List.of("external_gate_id", "adapter_id", "provider_type", "completion_mode")),
            Map.entry("external_gate_resolved", List.of("external_gate_id", "route", "resolution_source", "reason_code")),
            Map.entry("external_gate_timed_out", List.of("external_gate_id", "deadline_at")),
            Map.entry("external_gate_technical_failure", List.of("error_code", "error_message")),
            Map.entry("external_gate_delivery_unknown", List.of("external_gate_id", "reason")),
            Map.entry("human_takeover_started", List.of("completion_mode", "comment")),
            Map.entry("human_takeover_continue_requested", List.of("completion_mode", "comment")),
            Map.entry("human_takeover_completed", List.of("completion_mode", "comment")),
            Map.entry("human_takeover_validation_failed", List.of("completion_mode", "error_code", "error_category",
                    "repository_alias")),
            Map.entry("human_takeover_fetch_failed", List.of("completion_mode", "error_code", "error_category",
                    "repository_alias")),
            Map.entry("agent_invocation_started", List.of("node_id", "node_model", "session_mode")),
            Map.entry("agent_invocation_finished", List.of("node_id", "status", "stop_reason", "turn_no")),
            Map.entry("agent_session_selected", List.of("node_id", "requested_model", "effective_model", "session_mode")),
            Map.entry("token_usage_captured", List.of("node_id", "usage")),
            Map.entry("token_usage_unavailable", List.of("node_id", "coding_agent", "turn_no", "source")),
            Map.entry("token_usage_capture_failed", List.of("coding_agent")),
            Map.entry("ai_retry_continuation_requested", List.of("node_id", "turn_no", "continuation_no")),
            Map.entry("ai_retry_continuation_succeeded", List.of("node_id", "turn_no", "continuation_no")),
            Map.entry("ai_retry_continuation_failed", List.of("node_id", "turn_no", "continuation_no", "error_code",
                    "error_message")),
            Map.entry("transition_not_found", List.of("node_id", "requested_route", "available_routes")),
            Map.entry("ai_static_route_ignored", List.of("node_id", "route", "routing_type")),
            Map.entry("publish_started", List.of("publish_mode")),
            Map.entry("publish_commit_succeeded", List.of("publish_commit_sha")),
            Map.entry("publish_pr_succeeded", List.of("pr_url", "pr_number")),
            Map.entry("publish_push_succeeded", List.of("work_branch")),
            Map.entry("publish_pr_group_merged", List.of("repositories")),
            Map.entry("publish_pr_group_rejected", List.of("rejected_repositories")),
            Map.entry("publish_failed", List.of("step", "error_code", "error_message")),
            Map.entry("publish_commit_skipped", List.of("reason")),
            Map.entry("publish_awaiting_pr_merge", List.of("publish_mode", "merge_hint")),
            Map.entry("publish_retry_requested", List.of("failed_step")),
            Map.entry("publish_stale_pr_recreated", List.of("stale_pr_url")),
            Map.entry("publish_target_sync_finished", List.of("target_branch")),
            Map.entry("publish_target_push_finished", List.of("target_branch")));

    /** Типы, событие которых в журнале — неудача. */
    private static final Set<String> FAILED_TYPES = Set.of(
            "run_failed", "run_crashed", "node_execution_failed", "publish_failed", "publish_pr_group_rejected",
            "node_auto_retry_exhausted", "node_validation_failed", "checkpoint_creation_failed",
            "token_usage_capture_failed", "ai_retry_continuation_failed", "transition_not_found",
            "external_gate_timed_out", "external_gate_technical_failure", "external_gate_delivery_unknown",
            "human_takeover_validation_failed", "human_takeover_fetch_failed");

    private static final Map<String, String> ACTIONS = Map.ofEntries(
            Map.entry("transition_applied", "run.stage_changed"),
            Map.entry("node_execution_started", "run.node_started"),
            Map.entry("node_execution_failed", "run.node_failed"),
            Map.entry("node_execution_cancelled", "run.node_cancelled"),
            Map.entry("node_execution_succeeded", "run.node_succeeded"),
            Map.entry("node_auto_retry_scheduled", "run.node_retry_scheduled"),
            Map.entry("node_auto_retry_exhausted", "run.node_retry_exhausted"),
            Map.entry("token_usage_captured", "agent.token_usage"),
            Map.entry("token_usage_unavailable", "agent.token_usage_unavailable"),
            Map.entry("token_usage_capture_failed", "agent.token_usage_capture_failed"),
            Map.entry("ai_retry_continuation_requested", "agent.retry_continuation_requested"),
            Map.entry("ai_retry_continuation_succeeded", "agent.retry_continuation_succeeded"),
            Map.entry("ai_retry_continuation_failed", "agent.retry_continuation_failed"),
            Map.entry("transition_not_found", "agent.action_unmatched"),
            Map.entry("ai_static_route_ignored", "agent.static_route_ignored"),
            Map.entry("external_gate_opened", "gate.external_opened"),
            Map.entry("external_gate_resolved", "gate.external_resolved"),
            Map.entry("external_gate_timed_out", "gate.external_timed_out"),
            Map.entry("external_gate_technical_failure", "gate.external_technical_failure"),
            Map.entry("external_gate_delivery_unknown", "gate.external_delivery_unknown"),
            Map.entry("human_takeover_started", "run.human_takeover_started"),
            Map.entry("human_takeover_continue_requested", "run.human_takeover_continue_requested"),
            Map.entry("human_takeover_completed", "run.human_takeover_completed"),
            Map.entry("human_takeover_validation_failed", "run.human_takeover_validation_failed"),
            Map.entry("human_takeover_fetch_failed", "run.human_takeover_fetch_failed"),
            Map.entry("failure_snapshot_push_result", "failure_snapshot.push_result"));

    private final UserActivityRecorder recorder;
    private final ExecutionRunRepository runs;
    private final ObjectMapper objectMapper;

    public RunAuditJournalBridge(UserActivityRecorder recorder, ExecutionRunRepository runs, ObjectMapper objectMapper) {
        this.recorder = recorder;
        this.runs = runs;
        this.objectMapper = objectMapper;
    }

    /** Обрабатывает ли мост такой тип события аудита запуска. */
    public boolean handles(String eventType) {
        return eventType != null && CARRIED_KEYS.containsKey(eventType);
    }

    /** Переводит событие аудита запуска в системное событие журнала. Ошибка моста не мешает запуску. */
    public void forward(AuditEventEntity event) {
        if (!handles(event.getEventType())) {
            return;
        }
        try {
            forwardQuietly(event);
        } catch (RuntimeException bridgeFailure) {
            log.warn("user_activity_run_audit_bridge_failed type={} runId={}",
                    event.getEventType(), event.getRunId(), bridgeFailure);
        }
    }

    private void forwardQuietly(AuditEventEntity event) {
        String eventType = event.getEventType();
        JsonNode payload = parse(event.getPayloadJson());
        // запуск benchmark не приходит по HTTP — другого события о его создании нет
        if ("run_created".equals(eventType) && !BENCHMARK_LAUNCH.equals(text(payload, "launch_source"))) {
            return;
        }
        Optional<RunEntity> run = event.getRunId() == null ? Optional.empty() : runs.findById(event.getRunId());
        boolean human = event.getActorType() == ActorType.HUMAN && event.getActorId() != null;
        Map<String, Object> details = carried(eventType, payload);
        if (human) {
            details.put("actor_id", event.getActorId());
        }
        recorder.record(UserActivityRecord.builder()
                .type(typeOf(eventType))
                .action(actionOf(eventType))
                .userId(human ? event.getActorId() : SYSTEM_ACTOR)
                .displayName(human ? null : SYSTEM_ACTOR)
                .onBehalfOf(human ? null : onBehalfOf(event))
                .entityType("run")
                .entityId(event.getRunId() == null ? null : event.getRunId().toString())
                .projectId(run.map(RunEntity::getProjectId).orElse(null))
                .entityTitle(run.map(RunEntity::getFlowCanonicalName).orElse(null))
                .result(failed(eventType, payload) ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(text(payload, "error_code"))
                .errorMessage(text(payload, "error_message"))
                .details(details)
                .build());
    }

    private static String onBehalfOf(AuditEventEntity event) {
        return event.getActorType() == ActorType.AGENT && event.getActorId() != null
                ? "agent:" + event.getActorId() : SYSTEM_ACTOR;
    }

    private static UserActivityType typeOf(String eventType) {
        if (eventType.startsWith("gate_") || eventType.startsWith("external_gate_")) {
            return UserActivityType.GATE_EVENT;
        }
        if (eventType.startsWith("agent_") || eventType.startsWith("token_")
                || eventType.startsWith("ai_") || eventType.equals("transition_not_found")) {
            return UserActivityType.AGENT_EVENT;
        }
        if (eventType.startsWith("publish_")) {
            return UserActivityType.PUBLICATION_EVENT;
        }
        return UserActivityType.RUN_EVENT;
    }

    /** {@code run_failed → run.failed}, {@code publish_pr_succeeded → publication.pull_request_created}. */
    private static String actionOf(String eventType) {
        String action = ACTIONS.get(eventType);
        if (action != null) {
            return action;
        }
        int underscore = eventType.indexOf('_');
        String area = eventType.substring(0, underscore);
        return ("publish".equals(area) ? "publication" : area) + "." + eventType.substring(underscore + 1);
    }

    private static boolean failed(String eventType) {
        return FAILED_TYPES.contains(eventType);
    }

    /** Уход на узел обработки сбоя — неудача, даже если смена стадии формально прошла. */
    private static boolean failed(String eventType, JsonNode payload) {
        return failed(eventType) || eventType.equals("transition_applied") && text(payload, "error_code") != null;
    }

    /** Ключи действия из полезной нагрузки; контейнеры сжимаются до имён и числа элементов. */
    private static Map<String, Object> carried(String eventType, JsonNode payload) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (payload == null) {
            return details;
        }
        for (String key : CARRIED_KEYS.get(eventType)) {
            JsonNode value = payload.get(key);
            if (value == null || value.isNull()) {
                continue;
            }
            details.put(key, value.isContainerNode() ? condensed(value, 0) : cut(value.asText()));
        }
        switch (eventType) {
            case "publish_pr_succeeded" -> details.put("outcome", "pull_request_created");
            case "publish_push_succeeded" -> details.put("outcome", "branch_pushed");
            case "publish_pr_group_merged" -> details.put("outcome", "pull_request_merged");
            default -> { }
        }
        return details;
    }

    /** Объект — его скалярные поля; список скаляров — до двадцати значений; прочее — число элементов. */
    private static Object condensed(JsonNode node, int depth) {
        if (node.isObject() && depth < 2) {
            Map<String, Object> condensed = new LinkedHashMap<>();
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                JsonNode value = field.getValue();
                if (!value.isContainerNode()) {
                    condensed.put(field.getKey(), cut(value.asText()));
                }
            }
            return condensed;
        }
        if (node.isArray() && node.size() <= MAX_LIST_ITEMS) {
            List<Object> items = new ArrayList<>();
            for (JsonNode item : node) {
                if (item.isContainerNode()) {
                    return Map.of("count", node.size());
                }
                items.add(cut(item.asText()));
            }
            return items;
        }
        return Map.of("count", node.size());
    }

    private static String text(JsonNode payload, String key) {
        if (payload == null) {
            return null;
        }
        JsonNode value = payload.get(key);
        return value == null || value.isNull() || !value.isValueNode() ? null : cut(value.asText());
    }

    private static String cut(String value) {
        return value.length() <= MAX_TEXT ? value : value.substring(0, MAX_TEXT);
    }

    private JsonNode parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException ex) {
            return null;
        }
    }
}
