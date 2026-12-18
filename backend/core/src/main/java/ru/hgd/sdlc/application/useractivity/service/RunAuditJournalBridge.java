package ru.hgd.sdlc.application.useractivity.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.useractivity.service.ComponentAvailabilityTracker.ComponentKind;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Мост из аудита запуска в журнал действий. Платформа уже пишет аудит запуска — жизненный
 * цикл, гейты, вызовы агента, публикацию; выбранные его события здесь переводятся в общие
 * системные события журнала, чтобы расследование не прыгало между двумя хранилищами.
 * <p>
 * Переносятся факт и параметры, не содержимое: из полезной нагрузки аудита берутся только
 * ключи действия — вывод агента, тексты промптов и диффы не уходят. Создание запуска мост
 * переносит только для источников без своего события (benchmark): запрос человека, внешний API
 * и расписание уже записаны точкой захвата.
 * <p>
 * Теми же событиями питается доступность компонентов: конец вызова агента говорит о его
 * доступности, разрешение и технический отказ внешнего гейта — о доступности адаптера.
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
            Map.entry("run_cancelled", List.of("from_status", "comment")),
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
            Map.entry("external_gate_timed_out", List.of("external_gate_id", "deadline_at", "error_code", "error_message")),
            Map.entry("external_gate_technical_failure", List.of("error_code", "error_message")),
            Map.entry("external_gate_delivery_unknown", List.of("external_gate_id", "reason")),
            Map.entry("human_takeover_started", List.of("completion_mode", "comment")),
            Map.entry("human_takeover_continue_requested", List.of("completion_mode", "comment")),
            Map.entry("human_takeover_completed", List.of("completion_mode", "comment")),
            Map.entry("human_takeover_validation_failed", List.of("completion_mode", "error_code", "error_category",
                    "repository_alias")),
            Map.entry("human_takeover_fetch_failed", List.of("completion_mode", "error_code", "error_category",
                    "repository_alias")),
            Map.entry("agent_invocation_started", List.of("node_id", "node_model", "session_mode", "turn_no", "coding_agent")),
            Map.entry("agent_invocation_finished", List.of("node_id", "status", "stop_reason", "turn_no", "coding_agent")),
            Map.entry("agent_session_selected", List.of("node_id", "requested_model", "effective_model", "session_mode",
                    "coding_agent")),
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
            Map.entry("publish_commit_succeeded", List.of("publish_commit_sha", "repository_alias")),
            Map.entry("publish_pr_succeeded", List.of("pr_url", "pr_number", "repository_alias")),
            Map.entry("publish_push_succeeded", List.of("work_branch", "repositories")),
            Map.entry("publish_pr_group_merged", List.of("repositories")),
            Map.entry("publish_pr_group_rejected", List.of("rejected_repositories", "error_code", "error_message")),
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

    /** Вызов агента одним актом: начало, выбор сессии и конец относятся к агенту, которого вызвали. */
    private static final Set<String> AGENT_INVOCATIONS = Set.of(
            "agent_invocation_started", "agent_session_selected", "agent_invocation_finished");

    /** Отказы агента класса недоступности: транспорт, таймаут, процесс не стартовал или умер, каталог моделей не получен. */
    private static final Set<String> AGENT_UNAVAILABILITY_CODES = Set.of(
            "ACP_TIMEOUT", "ACP_CALL_FAILED", "ACP_CLIENT_GONE", "ACP_IO_FAILED", "ACP_PROCESS_START_FAILED",
            "ACP_PROCESS_TERMINATED", "CODING_AGENT_MODEL_CATALOG_UNAVAILABLE",
            // неперехваченный транспорт попадает в аудит именем класса
            "SocketTimeoutException", "ConnectException", "UnknownHostException", "ResourceAccessException");
    /** Отказы адаптера класса недоступности: транспорт не донёс задание, доставка неизвестна, система ответила 5xx. */
    private static final Set<String> GATE_UNAVAILABILITY_CODES = Set.of(
            "TRANSPORT_UNREACHABLE", "DELIVERY_UNKNOWN", "PROVIDER_UNAVAILABLE");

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

    private static final String DELIVERY_UNKNOWN = "DELIVERY_UNKNOWN";

    private final UserActivityRecorder recorder;
    private final ExecutionRunRepository runs;
    private final ObjectMapper objectMapper;
    private final UserRepository users;
    /** Выполнения внешних гейтов: по ним событие исхода называет адаптер; в урезанных контекстах хранилища нет. */
    private final ObjectProvider<ExternalGateExecutionRepository> gates;
    private final ObjectProvider<ComponentAvailabilityTracker> availability;

    @Autowired
    public RunAuditJournalBridge(UserActivityRecorder recorder, ExecutionRunRepository runs, ObjectMapper objectMapper,
                                 UserRepository users, ObjectProvider<ExternalGateExecutionRepository> gates,
                                 ObjectProvider<ComponentAvailabilityTracker> availability) {
        this.recorder = recorder;
        this.runs = runs;
        this.objectMapper = objectMapper;
        this.users = users;
        this.gates = gates;
        this.availability = availability;
    }

    public RunAuditJournalBridge(UserActivityRecorder recorder, ExecutionRunRepository runs, ObjectMapper objectMapper,
                                 UserRepository users) {
        this(recorder, runs, objectMapper, users, null, null);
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
        String login = human ? loginOf(event.getActorId()) : null;
        Map<String, Object> details = carried(eventType, payload);
        if (human) {
            details.put("actor_id", login);
        }
        recorder.record(UserActivityRecord.builder()
                .type(typeOf(eventType))
                .action(actionOf(eventType))
                .userId(human ? login : SYSTEM_ACTOR)
                .displayName(human ? null : SYSTEM_ACTOR)
                .onBehalfOf(human ? null : onBehalfOf(event, eventType, payload))
                .entityType("run")
                .entityId(event.getRunId() == null ? null : event.getRunId().toString())
                .projectId(run.map(RunEntity::getProjectId).orElse(null))
                .entityTitle(run.map(RunEntity::getFlowCanonicalName).orElse(null))
                .result(failed(eventType, payload) ? ActivityResult.FAILURE : ActivityResult.SUCCESS)
                .errorCode(text(payload, "error_code"))
                .errorMessage(text(payload, "error_message"))
                .details(details)
                .build());
        trackAvailability(eventType, payload, event, run.map(RunEntity::getProjectId).orElse(null));
    }

    /** Доступность агента и адаптера внешнего гейта по исходу, который уже прошёл через мост. */
    private void trackAvailability(String eventType, JsonNode payload, AuditEventEntity event, UUID projectId) {
        ComponentAvailabilityTracker tracker = availability == null ? null : availability.getIfAvailable();
        if (tracker == null) {
            return;
        }
        try {
            switch (eventType) {
                case "agent_invocation_finished" -> trackAgent(payload, projectId, tracker);
                case "external_gate_resolved", "external_gate_technical_failure", "external_gate_delivery_unknown" ->
                        trackGateAdapter(eventType, payload, event, projectId, tracker);
                default -> { }
            }
        } catch (RuntimeException trackingFailure) {
            log.warn("user_activity_component_tracking_failed type={} runId={}", eventType, event.getRunId(), trackingFailure);
        }
    }

    /** Отменённый вызов о доступности не говорит: его прервала платформа, а не агент. */
    private static void trackAgent(JsonNode payload, UUID projectId, ComponentAvailabilityTracker tracker) {
        String agent = text(payload, "coding_agent");
        String status = text(payload, "status");
        if (agent == null || status == null || "cancelled".equals(status)) {
            return;
        }
        String code = text(payload, "error_code");
        if ("failed".equals(status) && code != null && AGENT_UNAVAILABILITY_CODES.contains(code)) {
            tracker.failed(ComponentKind.CODING_AGENT, agent, projectId, code, text(payload, "error_message"));
        } else {
            tracker.succeeded(ComponentKind.CODING_AGENT, agent, projectId);
        }
    }

    private void trackGateAdapter(String eventType, JsonNode payload, AuditEventEntity event, UUID projectId,
                                  ComponentAvailabilityTracker tracker) {
        String adapter = adapterOf(event);
        if (adapter == null) {
            return;
        }
        boolean deliveryUnknown = "external_gate_delivery_unknown".equals(eventType);
        // у неизвестной доставки свой код и причина, а не код ошибки адаптера
        String code = deliveryUnknown ? DELIVERY_UNKNOWN : text(payload, "error_code");
        if ("external_gate_resolved".equals(eventType) || code == null || !GATE_UNAVAILABILITY_CODES.contains(code)) {
            tracker.succeeded(ComponentKind.EXTERNAL_GATE_ADAPTER, adapter, projectId);
        } else {
            tracker.failed(ComponentKind.EXTERNAL_GATE_ADAPTER, adapter, projectId, code,
                    text(payload, deliveryUnknown ? "reason" : "error_message"));
        }
    }

    /** Имя адаптера — по выполнению гейта попытки запуска; в событии исхода его нет. */
    private String adapterOf(AuditEventEntity event) {
        if (gates == null || event.getNodeExecutionId() == null) {
            return null;
        }
        ExternalGateExecutionRepository repository = gates.getIfAvailable();
        if (repository == null) {
            return null;
        }
        try {
            return repository.findByNodeExecutionId(event.getNodeExecutionId())
                    .map(ExternalGateExecutionEntity::getAdapterId).orElse(null);
        } catch (RuntimeException lookupFailure) {
            log.debug("user_activity_gate_lookup_failed nodeExecutionId={}", event.getNodeExecutionId(), lookupFailure);
            return null;
        }
    }

    /** Актёр-человек назван логином; идентификатор учётной записи (так пишет ответ на уточнение) заменяется логином. */
    private String loginOf(String actorId) {
        UUID id = uuid(actorId);
        if (id == null) {
            return actorId;
        }
        try {
            return users.findById(id).map(User::getUsername).orElse(actorId);
        } catch (RuntimeException lookupFailure) {
            // справочник недоступен — событие не теряется, актёр остаётся идентификатором
            log.debug("user_activity_actor_lookup_failed actor={}", actorId, lookupFailure);
            return actorId;
        }
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    private static String onBehalfOf(AuditEventEntity event, String eventType, JsonNode payload) {
        if (event.getActorType() == ActorType.AGENT && event.getActorId() != null) {
            return "agent:" + event.getActorId();
        }
        // начало вызова и выбор сессии пишет платформа, а не агент: вызов всё равно относится к агенту
        String agent = AGENT_INVOCATIONS.contains(eventType) ? text(payload, "coding_agent") : null;
        return agent == null ? SYSTEM_ACTOR : "agent:" + agent;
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

    /** Событие с кодом ошибки — неудача, даже если формально оно прошло: уход на узел обработки сбоя, запрос повтора агента. */
    private static boolean failed(String eventType, JsonNode payload) {
        return failed(eventType) || text(payload, "error_code") != null;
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

    /**
     * Текст поля полезной нагрузки — очищенный от знаков, которых нет в столбцах журнала. Текст
     * ошибки не усекается: фабрика события сначала маскирует его и лишь затем усекает до столбца.
     */
    private static String text(JsonNode payload, String key) {
        if (payload == null) {
            return null;
        }
        JsonNode value = payload.get(key);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        return "error_message".equals(key) ? JournalText.clean(value.asText()) : cut(value.asText());
    }

    private static String cut(String value) {
        return JournalText.cut(JournalText.clean(value), MAX_TEXT);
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
