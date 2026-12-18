package ru.hgd.sdlc.adapters.rest.useractivity;

import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Подробности решений — вердикт, комментарий, роль согласующего — известны только телу запроса.
 * Контроллеры журнал не знают (граница закреплена архитектурным тестом), перехватчик тела не
 * читает. Поэтому решение снимается здесь, в белом списке маршрутов и полей: гейты и заявки
 * на публикацию, поля «вердикт», «комментарий», «роль», «причина»; отмена запуска — поле
 * «комментарий»; команды рабочему узлу — какой узел и какое его воплощение. Остальные запросы
 * advice не касается. Комментарий проходит общую маскировку деталей.
 */
@RestControllerAdvice
public class ActivityDecisionBodyAdvice extends RequestBodyAdviceAdapter {

    private static final Set<String> GATE_DECISION_SEGMENTS = Set.of(
            "review-decision", "start-review", "approve", "request-rework", "submit-input", "answer-clarification");
    private static final String PUBLICATIONS_PREFIX = "/api/publications/";
    private static final Set<String> CATALOGUE_SAVES = Set.of("flows/{}/save", "skills/{}/save", "subagents/{}/save");
    /** Возврат человека: {@code /api/gates/{gateId}/takeover/continue} может закончиться согласованием гейта. */
    private static final String TAKEOVER_CONTINUE = "gates/{}/takeover/continue";
    /** Поля тела сохранения записи каталога, которые попадают в событие: параметры записи, не её содержимое. */
    private static final List<String> CATALOGUE_FIELDS = List.of(
            "name", "lifecycle_status", "flow_kind", "skill_kind", "risk_level", "scope", "team_code",
            "publish", "release", "base_version");
    private static final String LAUNCH_PROFILE_UPSERT = "projects/{}/launch-profiles";
    private static final String RUN_CANCEL = "runs/{}/cancel";

    private final ActivityEntityChanges entityChanges;

    public ActivityDecisionBodyAdvice(ActivityEntityChanges entityChanges) {
        this.entityChanges = entityChanges;
    }

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        // конвертер читает тело через EmptyBodyCheckingHttpInputMessage — не ServletServerHttpRequest,
        // поэтому запрос берётся из контекста фреймворка, а не из inputMessage
        if (body != null && RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            try {
                capture(attributes.getRequest(), body);
                captureLaunchProfileBefore(attributes.getRequest(), body);
            } catch (RuntimeException ignored) {
                // подробности — украшение события; unreadable body не должен мешать запросу
            }
        }
        return body;
    }

    /** Состояние профиля запуска нужно взять до контроллера, а ключ сохранения — имя в теле. */
    private void captureLaunchProfileBefore(HttpServletRequest request, Object body) {
        if (!(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern)
                || !LAUNCH_PROFILE_UPSERT.equals(UserActivityRoutes.shape(pattern))) {
            return;
        }
        Map<String, String> variables = UserActivityRoutes.uriVariables(request);
        String projectId = UserActivityRoutes.projectId(variables);
        entityChanges.captureLaunchProfileBefore(request,
                projectId == null ? null : UUID.fromString(projectId), text(ActivityResponseFacts.read(body, "name")));
    }

    private static String text(Object value) {
        return value instanceof String string ? string : null;
    }

    static void capture(HttpServletRequest request, Object body) {
        if (!(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern)) {
            return;
        }
        Map<String, Object> details;
        if (pattern.startsWith(PUBLICATIONS_PREFIX)) {
            details = publication(pattern, body);
        } else if (UserActivityRoutes.shape(pattern).equals(RUN_CANCEL)) {
            details = runCancel(body);
        } else if (pattern.contains("/gates/")) {
            details = gate(pattern, body);
        } else if (CATALOGUE_SAVES.contains(UserActivityRoutes.shape(pattern))) {
            details = catalogueSave(body);
        } else if (UserActivityRoutes.isWorkerOperation(request.getMethod(), pattern)) {
            details = workerOperation(body);
        } else {
            return;
        }
        ActivityRequestDetails.add(request, details);
    }

    private static Map<String, Object> publication(String pattern, Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("decision", lastSegment(pattern));
        putText(details, "comment", ActivityResponseFacts.read(body, "reason"));
        return details;
    }

    /** Отмена запуска: комментарий — единственное поле тела, которое уходит в событие. */
    private static Map<String, Object> runCancel(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        putText(details, "comment", ActivityResponseFacts.read(body, "comment"));
        return details;
    }

    private static Map<String, Object> gate(String pattern, Object body) {
        String segment = lastSegment(pattern);
        boolean takeoverContinue = UserActivityRoutes.shape(pattern).equals(TAKEOVER_CONTINUE);
        if (!GATE_DECISION_SEGMENTS.contains(segment) && !takeoverContinue) {
            return Map.of();
        }
        Map<String, Object> details = new LinkedHashMap<>();
        Object verdict = ActivityResponseFacts.read(body, "verdict");
        if (verdict == null) {
            verdict = ActivityResponseFacts.read(body, "initialVerdict");
        }
        if (takeoverContinue) {
            details.put("decision", "TAKEOVER_CONTINUE");
            putText(details, "completion_mode", ActivityResponseFacts.read(body, "completionMode"));
        } else if (verdict != null) {
            details.put("decision", String.valueOf(verdict));
        } else if (segment.equals("approve")) {
            details.put("decision", "APPROVE");
        } else if (segment.equals("request-rework")) {
            details.put("decision", "REWORK");
        } else if (segment.equals("submit-input")) {
            details.put("decision", "INPUT_SUBMITTED");
        } else if (segment.equals("answer-clarification")) {
            details.put("decision", "CLARIFICATION_ANSWERED");
        }
        putText(details, "comment", ActivityResponseFacts.read(body, "comment"));
        Object role = ActivityResponseFacts.read(body, "reviewerRole");
        if (role != null) {
            details.put("reviewer_role", String.valueOf(role));
        }
        Object instruction = ActivityResponseFacts.read(body, "instruction");
        if (instruction == null) {
            // у начала ревью инструкция лежит внутри вложенного запроса на доработку
            instruction = ActivityResponseFacts.read(ActivityResponseFacts.read(body, "rework"), "instruction");
        }
        if (instruction instanceof String text && !text.isBlank()) {
            details.put("instruction_present", true);
        }
        if (ActivityResponseFacts.read(body, "artifacts") instanceof Collection<?> artifacts) {
            details.put("artifacts_number", artifacts.size());
        }
        int answers = sizeOf(body instanceof JsonNode node ? node.get("answers") : ActivityResponseFacts.read(body, "answers"));
        if (answers >= 0) {
            details.put("answers_number", answers);
        }
        return details;
    }

    /** Число элементов контейнера; -1, если значения нет или это не контейнер. */
    private static int sizeOf(Object value) {
        if (value instanceof Map<?, ?> map) {
            return map.size();
        }
        if (value instanceof Collection<?> collection) {
            return collection.size();
        }
        if (value instanceof JsonNode node && node.isContainerNode()) {
            return node.size();
        }
        return -1;
    }

    /** Команда рабочему узлу: узел и его воплощения — идентификаторы, а не секреты; комментарий подтверждения восстановления. */
    private static Map<String, Object> workerOperation(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        putText(details, "worker_id", ActivityResponseFacts.read(body, "workerId"));
        putIdentifier(details, "incarnation_id", ActivityResponseFacts.read(body, "incarnationId"));
        putIdentifier(details, "predecessor_incarnation_id",
                ActivityResponseFacts.read(body, "predecessorIncarnationId"));
        putText(details, "comment", ActivityResponseFacts.read(body, "comment"));
        return details;
    }

    private static void putIdentifier(Map<String, Object> details, String key, Object value) {
        if (value != null) {
            details.put(key, String.valueOf(value));
        }
    }

    /** Сохранение записи каталога: статус, вид, уровень риска, публикация — без YAML, разметки и файлов. */
    private static Map<String, Object> catalogueSave(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        for (String field : CATALOGUE_FIELDS) {
            Object value = ActivityResponseFacts.read(body, camelCase(field));
            if (value instanceof String text) {
                putText(details, field, text);
            } else if (value instanceof Boolean || value instanceof Number) {
                details.put(field, value);
            }
        }
        Object content = ActivityResponseFacts.read(body, "files");
        if (content instanceof Collection<?> files) {
            details.put("files_number", files.size());
        }
        return details;
    }

    /** {@code base_version} → {@code baseVersion}: акцессор записи каталога назван как в Java. */
    private static String camelCase(String field) {
        StringBuilder name = new StringBuilder();
        boolean upper = false;
        for (char letter : field.toCharArray()) {
            if (letter == '_') {
                upper = true;
            } else {
                name.append(upper ? Character.toUpperCase(letter) : letter);
                upper = false;
            }
        }
        return name.toString();
    }

    private static void putText(Map<String, Object> details, String key, Object value) {
        if (value instanceof String text && !text.isBlank()) {
            details.put(key, text);
        }
    }

    private static String lastSegment(String pattern) {
        int slash = pattern.lastIndexOf('/');
        return slash < 0 ? pattern : pattern.substring(slash + 1);
    }
}
