package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityResponseFacts;
import ru.hgd.sdlc.adapters.http.useractivity.UserActivityRoutes;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Факты действия, которые известны только телу запроса. Контроллеры журнал не знают (граница закреплена
 * архитектурным тестом), поэтому тело, прочитанное конвертером аргумента {@code @RequestBody}, совет
 * видит здесь. В журнал попадают только идентификаторы, числа, логические значения и значения из
 * закрытых словарей этого класса: комментарии, причины, роли согласующих, режимы завершения и прочий
 * текст тела журнал не читает.
 * <p>
 * Идентификаторы и режимы тела ({@code id}, {@code …_id}, {@code …_canonical_name}, режимы запуска)
 * совет запоминает по общему правилу {@link ActivityRequestFacts} — только для контроллера журнала
 * ({@link UserActivityHttpInterceptor#journals(Class)}); остальное он снимает по маршрутам ниже.
 */
@RestControllerAdvice
public class ActivityDecisionBodyAdvice extends RequestBodyAdviceAdapter {

    private static final String PUBLICATIONS_PREFIX = "/api/publications/";
    private static final Set<String> CATALOGUE_SAVES = Set.of("flows/{}/save", "skills/{}/save", "subagents/{}/save");
    /** Возврат человека: {@code /api/gates/{gateId}/takeover/continue} может закончиться согласованием гейта. */
    private static final String TAKEOVER_CONTINUE = "gates/{}/takeover/continue";
    /** Маршруты решений гейта: последний сегмент — само решение, когда тело вердикта не называет. */
    private static final Set<String> GATE_DECISION_SEGMENTS = Set.of(
            "review-decision", "start-review", "approve", "request-rework", "submit-input", "answer-clarification");
    /** Вердикт гейта — закрытый словарь домена; иное значение телом не признаётся. */
    private static final Set<String> GATE_VERDICTS = Set.of("APPROVE", "REWORK");
    /** Вопрос ассистенту (в поток и без потока). */
    private static final Set<String> ASSISTANT_CHAT = Set.of(
            "assistant/conversations/{}/chat", "assistant/conversations/{}/chat/stream");
    /** Решение по предложению ассистента: {@code POST /api/assistant/proposals/{id}/decide}, в теле — {@code action}. */
    private static final String ASSISTANT_DECIDE = "assistant/proposals/{}/decide";
    private static final Set<String> ASSISTANT_DECISIONS = Set.of("accept", "decline");
    private static final String LAUNCH_PROFILE_UPSERT = "projects/{}/launch-profiles";
    /** Включение и отключение сервера MCP: направление называет {@code enabled} тела. */
    private static final String MCP_ENABLED = "mcp-servers/{}/enabled";
    /** Доступ product owner к профилю запуска: выдачу и снятие называет {@code shared_with_product_owner} тела. */
    private static final String PRODUCT_OWNER_ACCESS = "launch-profiles/{}/product-owner-access";
    /** Поля-перечисления сохранения записи каталога — те же значения, что принимает служба каталога. */
    private static final List<String> CATALOGUE_ENUMS = List.of("lifecycle_status", "flow_kind", "skill_kind", "scope");
    private static final Map<String, Set<String>> CATALOGUE_VOCABULARY = Map.of(
            "lifecycle_status", Set.of("active", "deprecated", "retired"),
            "flow_kind", Set.of("analysis", "code", "delivery", "full-cycle"),
            "skill_kind", Set.of("analysis", "code", "review", "refactor", "qa", "ops", "plan"),
            "scope", Set.of("project", "team", "organization"));
    /** Версия записи, от которой сохраняют: только цифры и точки. */
    private static final Pattern VERSION = Pattern.compile("[0-9]+(?:\\.[0-9]+){0,3}");

    /**
     * Поля тела, по которым один маршрут служит противоположным операциями: они отличают создание
     * от изменения, включение от отключения, выдачу от снятия. Сами значения — не секреты.
     */
    private static final Map<String, String> DIRECTION_FIELDS = Map.of(
            LAUNCH_PROFILE_UPSERT, "expected_resource_version",
            MCP_ENABLED, "enabled",
            PRODUCT_OWNER_ACCESS, "shared_with_product_owner");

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
                if (UserActivityHttpInterceptor.journals(parameter.getContainingClass())) {
                    ActivityRequestFacts.remember(attributes.getRequest(), ActivityRequestFacts.read(body));
                }
                capture(attributes.getRequest(), body);
            } catch (RuntimeException ignored) {
                // подробности — украшение события; unreadable body не должен мешать запросу
            }
        }
        return body;
    }

    static void capture(HttpServletRequest request, Object body) {
        if (!(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern)) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        if (pattern.startsWith(PUBLICATIONS_PREFIX)) {
            details.putAll(publication(pattern));
        } else if (pattern.contains("/gates/")) {
            details.putAll(gate(pattern, body));
        } else if (CATALOGUE_SAVES.contains(UserActivityRoutes.shape(pattern))) {
            details.putAll(catalogueSave(body));
        } else if (UserActivityRoutes.isWorkerOperation(request.getMethod(), pattern)) {
            details.putAll(workerOperation(body));
        } else if (ASSISTANT_CHAT.contains(UserActivityRoutes.shape(pattern))) {
            details.putAll(assistantChat(body));
        } else if (UserActivityRoutes.shape(pattern).equals(ASSISTANT_DECIDE)) {
            details.putAll(assistantDecision(body));
        }
        details.putAll(direction(pattern, body));
        ActivityRequestDetails.add(request, details);
    }

    /** Поле направления операции для маршрута: число или логическое значение тела, как их прислал клиент. */
    private static Map<String, Object> direction(String pattern, Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        // окончание шаблона: вложенные ресурсы проекта начинаются с {@code projects/{}}
        String shape = UserActivityRoutes.shape(pattern);
        String field = DIRECTION_FIELDS.entrySet().stream().filter(entry -> shape.endsWith(entry.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse(null);
        // словарь и узел JSON несут имя поля как его прислал клиент (в змеиной или верблюжьей записи), объект — акцессор
        Object value = field == null ? null : plainField(body, ActivityRequestFacts.camelCase(field), field);
        if (value instanceof Boolean || value instanceof Number) {
            details.put(field, value);
        }
        return details;
    }

    /** Скаляр поля тела — словаря, JSON-узла или объекта с акцессором; null — поля или значения нет. */
    private static Object plainField(Object body, String name, String... alsoKnownAs) {
        Object value;
        if (body instanceof Map<?, ?> map) {
            value = map.get(name);
            for (int i = 0; value == null && i < alsoKnownAs.length; i++) {
                value = map.get(alsoKnownAs[i]);
            }
        } else if (body instanceof JsonNode node && node.isObject()) {
            value = node.get(name);
            for (int i = 0; value == null && i < alsoKnownAs.length; i++) {
                value = node.get(alsoKnownAs[i]);
            }
        } else {
            // объект: акцессор называется и верблюжьей, и змеиной записью поля (компоненты записи тела)
            value = null;
            List<String> candidates = new ArrayList<>(List.of(name));
            candidates.addAll(List.of(alsoKnownAs));
            for (String candidate : candidates) {
                value = ActivityResponseFacts.read(body, candidate);
                if (value != null) {
                    break;
                }
            }
        }
        return value instanceof JsonNode node ? node.isBoolean() ? node.booleanValue()
                : node.isNumber() ? node.numberValue() : node.isTextual() ? node.textValue() : null : value;
    }

    /** Решение по предложению ассистента — {@code accept} либо {@code decline} из закрытого словаря. */
    private static Map<String, Object> assistantDecision(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (plainField(body, "action") instanceof String action) {
            String decision = action.strip().toLowerCase(Locale.ROOT);
            if (ASSISTANT_DECISIONS.contains(decision)) {
                details.put("decision", decision);
            }
        }
        return details;
    }

    /** Заявка на публикацию: решение называет маршрут; причина из тела — текст, журнал её не читает. */
    private static Map<String, Object> publication(String pattern) {
        return Map.of("decision", UserActivityRoutes.lastSegment(pattern));
    }

    private static Map<String, Object> gate(String pattern, Object body) {
        String segment = UserActivityRoutes.lastSegment(pattern);
        boolean takeoverContinue = UserActivityRoutes.shape(pattern).equals(TAKEOVER_CONTINUE);
        if (!GATE_DECISION_SEGMENTS.contains(segment) && !takeoverContinue) {
            return Map.of();
        }
        Map<String, Object> details = new LinkedHashMap<>();
        String verdict = verdictOf(plainField(body, "verdict", "initialVerdict"));
        if (takeoverContinue) {
            details.put("decision", "TAKEOVER_CONTINUE");
        } else if (verdict != null) {
            details.put("decision", verdict);
        } else if (segment.equals("approve")) {
            details.put("decision", "APPROVE");
        } else if (segment.equals("request-rework")) {
            details.put("decision", "REWORK");
        } else if (segment.equals("submit-input")) {
            details.put("decision", "INPUT_SUBMITTED");
        } else if (segment.equals("answer-clarification")) {
            details.put("decision", "CLARIFICATION_ANSWERED");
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

    /** Вердикт из тела: имя константы или слово закрытого словаря; null — иного значения журнал не знает. */
    private static String verdictOf(Object verdict) {
        if (verdict instanceof Enum<?> constant) {
            return GATE_VERDICTS.contains(constant.name()) ? constant.name() : null;
        }
        return verdict instanceof String text && GATE_VERDICTS.contains(text) ? text : null;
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

    /** Команда рабочему узлу: узел и его воплощения — идентификаторы; комментарий подтверждения — текст, не читается. */
    private static Map<String, Object> workerOperation(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        putIdentifier(details, "worker_id", identifier(ActivityResponseFacts.read(body, "workerId")));
        putIdentifier(details, "incarnation_id", identifier(ActivityResponseFacts.read(body, "incarnationId")));
        putIdentifier(details, "predecessor_incarnation_id",
                identifier(ActivityResponseFacts.read(body, "predecessorIncarnationId")));
        return details;
    }

    /**
     * Вопрос ассистенту — только параметры хода: экран (константа закрытого перечисления домена), объекты,
     * о которых спросили ({@code тип:идентификатор}), длина вопроса и число приложенных изменений.
     * Сам вопрос, изменения, режим интерфейса и модель — содержимое, журнал их не читает.
     */
    private static Map<String, Object> assistantChat(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        putIdentifier(details, "screen", screen(ActivityResponseFacts.read(ActivityResponseFacts.read(body, "ui"), "screen")));
        entityReferences(details, ActivityResponseFacts.read(body, "entityIds"));
        if (ActivityResponseFacts.read(body, "message") instanceof String message) {
            details.put("message_chars", message.length());
        }
        int changes = sizeOf(ActivityResponseFacts.read(body, "changes"));
        if (changes >= 0) {
            details.put("changes_number", changes);
        }
        return details;
    }

    /** Экран — константа перечисления домена: строку из тела журнал за экран не принимает. */
    private static String screen(Object value) {
        return value instanceof Enum<?> constant ? constant.name() : null;
    }

    /** Объекты, о которых спросили: {@code тип:идентификатор}, до {@value AuditJournalDefaults.Details#MAX_CHAT_ENTITIES}; типы — отдельным списком. */
    private static void entityReferences(Map<String, Object> details, Object entityIds) {
        if (!(entityIds instanceof Collection<?> entities)) {
            return;
        }
        List<String> references = new ArrayList<>();
        Set<String> types = new LinkedHashSet<>();
        for (Object entity : entities) {
            String type = identifier(ActivityResponseFacts.read(entity, "type"));
            String id = identifier(ActivityResponseFacts.read(entity, "id"));
            if (type == null || id == null) {
                continue;
            }
            types.add(type);
            if (references.size() < AuditJournalDefaults.Details.MAX_CHAT_ENTITIES) {
                references.add(type + ":" + id);
            }
        }
        if (!types.isEmpty()) {
            details.put("entity_types", List.copyOf(types));
        }
        if (!references.isEmpty()) {
            details.put("entity_ids", List.copyOf(references));
        }
    }

    private static String identifier(Object value) {
        // экран — константа перечисления: в событии её имя, как на экране адреса
        String text = value instanceof Enum<?> constant ? constant.name()
                : value instanceof UUID uuid ? uuid.toString()
                : value instanceof String string ? string : null;
        // только знаки идентификатора: произвольный текст под именем параметра в журнал не попадает
        return text != null && text.length() <= AuditJournalDefaults.Refs.MAX_ID_LENGTH && ActivityRequestFacts.isIdentifierText(text)
                ? text : null;
    }

    private static void putIdentifier(Map<String, Object> details, String key, Object value) {
        if (value != null) {
            details.put(key, String.valueOf(value));
        }
    }

    /**
     * Сохранение записи каталога: статус, вид и область — из закрытых словарей, публикация и выпуск —
     * логические значения, версия — цифры и точки, файлы — числом; имя, тексты и YAML журнал не читает.
     */
    private static Map<String, Object> catalogueSave(Object body) {
        Map<String, Object> details = new LinkedHashMap<>();
        for (String field : CATALOGUE_ENUMS) {
            Object value = ActivityResponseFacts.read(body, ActivityRequestFacts.camelCase(field));
            String text = value instanceof Enum<?> constant ? constant.name()
                    : value instanceof String string ? string : null;
            String named = text == null ? null : text.strip().toLowerCase(Locale.ROOT);
            if (named != null && CATALOGUE_VOCABULARY.get(field).contains(named)) {
                details.put(field, named);
            }
        }
        for (String field : List.of("publish", "release")) {
            if (ActivityResponseFacts.read(body, field) instanceof Boolean flag) {
                details.put(field, flag);
            }
        }
        if (ActivityResponseFacts.read(body, "baseVersion") instanceof String version && VERSION.matcher(version).matches()) {
            details.put("base_version", version);
        }
        Object content = ActivityResponseFacts.read(body, "files");
        if (content instanceof Collection<?> files) {
            details.put("files_number", files.size());
        }
        return details;
    }
}
