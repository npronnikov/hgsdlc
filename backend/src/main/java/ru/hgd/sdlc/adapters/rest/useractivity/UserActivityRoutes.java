package ru.hgd.sdlc.adapters.rest.useractivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Таблица маршрутов журнала действий: по методу и шаблону пути решает, каким типом
 * записывать запрос, и выводит имя действия из пути ({@code run_schedules.pause}).
 */
final class UserActivityRoutes {

    enum Kind {
        /** Не записывать: у этой точки явный захват в сервисе. */
        SKIP,
        MUTATION,
        SETTINGS,
        ASSISTANT_REQUEST,
        ASSISTANT_DECIDED,
        /** Чтение самого журнала: доступ к записям журнала протоколируется отдельным событием. */
        JOURNAL_ACCESS
    }

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private static final String ADAPTERS = "projects/{}/external-gates/adapters";
    private static final String SCHEDULE_TRIGGER = "run-schedules/{}/trigger";

    /**
     * Вложенные ресурсы проекта: {@code /api/projects/{projectId}/mcp-servers/{id}} меняет сервер,
     * а не проект. Чего нет в таблице ({@code archive}, {@code rules}, {@code webhooks/settings}),
     * меняет сам проект.
     */
    private static final Map<String, String> PROJECT_SUB_RESOURCES = Map.of(
            "launch-profiles", "launch_profile",
            "mcp-servers", "mcp_server",
            "webhooks/outbound", "outbound_webhook",
            "external-gates/adapters", "external_gate_adapter",
            "runs", "run");

    private UserActivityRoutes() {
    }

    static boolean isMutating(String method) {
        return method != null && !SAFE_METHODS.contains(method.toUpperCase(Locale.ROOT));
    }

    private static final String JOURNAL_LIST = "/api/user-activity";

    /** Пути, чтение которых — не просмотр данных: вход, служебные и потоковые эндпоинты, сам журнал. */
    private static final List<String> VIEW_EXCLUDED_PREFIXES = List.of(
            "/api/auth/", "/api/health", "/api/system/", "/api/user-activity",
            "/api/app-logs/", "/api/assistant/events");

    /** Чтение данных, которое протоколируется как пассивная операция: всё, кроме исключений выше. */
    static boolean isView(String method, String pattern) {
        return pattern != null && !isMutating(method) && pattern.startsWith("/api/")
                && VIEW_EXCLUDED_PREFIXES.stream().noneMatch(pattern::startsWith);
    }

    /** Что именно открыли: журнал запуска или диалог, раздел администрирования либо сущность и список. */
    static String viewKind(String pattern) {
        String rest = pattern.substring("/api/".length());
        if (rest.startsWith("settings/") || rest.startsWith("admin/") || rest.startsWith("runtime/")
                || rest.startsWith("gates/inbox")) {
            return "admin_section";
        }
        String last = lastLiteralSegment(rest);
        if (last != null && VIEW_LOG_SEGMENTS.contains(last)) {
            return "log";
        }
        return "resource";
    }

    private static final Set<String> VIEW_LOG_SEGMENTS = Set.of(
            "audit", "log", "logs", "diff", "changes", "file", "chat", "clarification", "review", "review-comments",
            "messages", "tree", "artifacts");

    /** Вид журнала или раздел администрирования — последний буквальный сегмент пути. */
    static String viewSection(String pattern) {
        String rest = pattern.substring("/api/".length());
        String last = lastLiteralSegment(rest);
        return last == null ? rest.replace('/', '.') : last;
    }

    private static String lastLiteralSegment(String path) {
        String found = null;
        for (String segment : path.split("/")) {
            if (!segment.isBlank() && !isVariable(segment)) {
                found = segment;
            }
        }
        return found;
    }

    static Kind classify(String method, String pattern) {
        if (pattern == null) {
            return Kind.SKIP;
        }
        String verb = method == null ? "" : method.toUpperCase(Locale.ROOT);
        if (!isMutating(verb)) {
            // чтение журнала — не просмотр ресурса, а доступ к записям; у выгрузки свой захват
            return JOURNAL_LIST.equals(pattern) ? Kind.JOURNAL_ACCESS : Kind.SKIP;
        }
        if (pattern.startsWith("/api/auth/")
                || pattern.startsWith("/api/admin/users")
                || pattern.startsWith("/api/settings/user-activity")) {
            return Kind.SKIP;
        }
        // имена переменных пути в сравнении не участвуют: у расписания в пути {scheduleId}
        String shape = shape(pattern);
        // Ключ показывается один раз в ответе — событие пишется в ApiKeyService вместе с именем ключа
        if (verb.equals("POST") && shape.equals("settings/api-keys")) {
            return Kind.SKIP;
        }
        // Ручной запуск расписания записывает служба запуска: ей известен созданный запуск,
        // а событие должно остаться действием человека, а не планировщика
        if (verb.equals("POST") && shape.equals(SCHEDULE_TRIGGER)) {
            return Kind.SKIP;
        }
        // Callback-токен адаптера записывает ExternalAdapterConfigService: ему известны
        // имя и идентификатор адаптера, а событие живёт в той же транзакции, что и токен
        if ((verb.equals("POST") && shape.equals(ADAPTERS))
                || ((verb.equals("PUT") || verb.equals("PATCH")) && shape.equals(ADAPTERS + "/{}"))
                || (verb.equals("POST") && shape.equals(ADAPTERS + "/{}/callback-token/rotate"))) {
            return Kind.SKIP;
        }
        if (shape.equals("assistant/conversations/{}/chat")
                || shape.equals("assistant/conversations/{}/chat/stream")) {
            return Kind.ASSISTANT_REQUEST;
        }
        if (shape.equals("assistant/proposals/{}/decide")) {
            return Kind.ASSISTANT_DECIDED;
        }
        if (pattern.startsWith("/api/settings/")) {
            return Kind.SETTINGS;
        }
        return Kind.MUTATION;
    }

    /** {@code /api/run-schedules/{id}/pause} + POST → {@code run_schedules.pause}; {@code /api/projects} + POST → {@code projects.create}. */
    static String action(String method, String pattern) {
        List<String> segments = segments(pattern);
        if (segments.isEmpty()) {
            return "api." + verb(method);
        }
        List<String> names = new ArrayList<>();
        for (String segment : segments) {
            if (!isVariable(segment)) {
                names.add(segment.replace('-', '_'));
            }
        }
        boolean lastIsVariable = isVariable(segments.get(segments.size() - 1));
        boolean lastLiteralAfterVariable = !lastIsVariable && segments.size() >= 2
                && isVariable(segments.get(segments.size() - 2));
        String base = String.join(".", names);
        if (lastIsVariable) {
            return base + "." + verb(method);
        }
        if (lastLiteralAfterVariable) {
            return base;
        }
        return base + "." + verb(method);
    }

    /**
     * Тип сущности — последний буквальный сегмент перед первой переменной пути:
     * {@code /api/assistant/conversations/{id}/chat} → {@code conversation},
     * {@code /api/run-schedules/{id}/pause} → {@code run_schedule}. Для вложенного ресурса
     * проекта сущность — он сам: {@code /api/projects/{projectId}/mcp-servers/{id}} → {@code mcp_server}.
     */
    static String entityType(String pattern) {
        List<String> segments = segments(pattern);
        for (int i = 1; i < segments.size(); i++) {
            if (isVariable(segments.get(i))) {
                if ("projects".equals(segments.get(i - 1)) && i + 1 < segments.size()) {
                    String nested = nestedResourceType(segments.subList(i + 1, segments.size()));
                    if (nested != null) {
                        return nested;
                    }
                }
                break;
            }
        }
        String type = null;
        for (String segment : segments) {
            if (isVariable(segment)) {
                break;
            }
            type = singular(segment.replace('-', '_'));
        }
        if ("launch".equals(type) && segments.size() >= 2 && "runs".equals(segments.get(segments.size() - 2))) {
            return "run";
        }
        return type;
    }

    /**
     * Создание: сущность появляется только в ответе. Если в пути есть чужой идентификатор
     * ({@code launch-profiles/{profileId}/runs}), идентификатор из ответа важнее.
     */
    static boolean creates(String method, String pattern) {
        if (method == null || !"POST".equalsIgnoreCase(method)) {
            return false;
        }
        return action(method, pattern).endsWith(".create") || shape(pattern).endsWith("launch-profiles/{}/runs");
    }

    /** Шаблон без имён переменных: {@code /api/run-schedules/{scheduleId}/trigger} → {@code run-schedules/{}/trigger}. */
    static String shape(String pattern) {
        if (pattern == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (String segment : segments(pattern)) {
            parts.add(isVariable(segment) ? "{}" : segment);
        }
        return String.join("/", parts);
    }

    /**
     * Вложенный ресурс проекта — сам является сущностью: {@code mcp-servers} → {@code mcp_server}.
     * Запуск из профиля запуска создаёт запуск, а не меняет профиль.
     */
    private static String nestedResourceType(List<String> rest) {
        if (rest.size() >= 3 && isVariable(rest.get(1)) && rest.get(2).equals("runs")) {
            return "run";
        }
        StringBuilder resource = new StringBuilder(rest.get(0));
        for (int i = 1; i < rest.size() && !isVariable(rest.get(i)); i++) {
            resource.append('/').append(rest.get(i));
        }
        return PROJECT_SUB_RESOURCES.get(resource.toString());
    }

    /**
     * Идентификатор сущности с учётом её типа: если сущность — сам проект, идентификатор
     * проекта и есть идентификатор сущности.
     */
    static String entityId(String pattern, Map<String, String> uriVariables) {
        String nested = entityId(uriVariables);
        return nested != null ? nested : "project".equals(entityType(pattern)) ? projectId(uriVariables) : null;
    }

    /** Последняя переменная пути, кроме идентификатора проекта: у {@code /a/{projectId}/b/{id}} это {@code {id}}. */
    static String entityId(Map<String, String> uriVariables) {

        if (uriVariables == null) {
            return null;
        }
        String found = null;
        for (Map.Entry<String, String> entry : uriVariables.entrySet()) {
            if (!entry.getKey().toLowerCase(Locale.ROOT).equals("projectid") && entry.getValue() != null) {
                found = entry.getValue();
            }
        }
        return found;
    }

    static boolean isPublication(String pattern) {
        return pattern != null && pattern.startsWith("/api/publications/");
    }

    /** Последний сегмент шаблона пути: {@code …/versions/{version}/approve} → {@code approve}. */
    static String lastSegment(String pattern) {
        int slash = pattern.lastIndexOf('/');
        return slash < 0 ? pattern : pattern.substring(slash + 1);
    }

    /**
     * Для заявки на публикацию сущность — сам сценарий, навык или субагент (первая переменная
     * пути), а не версия: изменение версии — это деталь события.
     */
    static String publicationEntityId(String pattern, Map<String, String> uriVariables) {
        if (uriVariables == null) {
            return null;
        }
        // порядок берём из шаблона пути: порядок ключей в карте переменных не гарантирован
        for (String segment : segments(pattern)) {
            if (isVariable(segment) && !segment.equalsIgnoreCase("{projectId}")) {
                String value = uriVariables.get(segment.substring(1, segment.length() - 1));
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    static String projectId(Map<String, String> uriVariables) {
        return uriVariables == null ? null : uriVariables.get("projectId");
    }

    private static List<String> segments(String pattern) {
        List<String> segments = new ArrayList<>();
        if (pattern == null) {
            return segments;
        }
        for (String segment : pattern.split("/")) {
            if (!segment.isBlank()) {
                segments.add(segment);
            }
        }
        if (segments.size() > 1 && segments.get(0).equals("api")) {
            segments.remove(0);
        }
        // /api/external/v1/... — внешний API, версия и префикс в имя действия не входят
        if (segments.size() > 2 && segments.get(0).equals("external") && segments.get(1).equals("v1")) {
            segments.remove(0);
            segments.remove(0);
        }
        return segments;
    }

    private static boolean isVariable(String segment) {
        return segment.startsWith("{") && segment.endsWith("}");
    }

    private static String verb(String method) {
        return switch (method == null ? "" : method.toUpperCase(Locale.ROOT)) {
            case "POST" -> "create";
            case "PUT", "PATCH" -> "update";
            case "DELETE" -> "delete";
            default -> method == null ? "call" : method.toLowerCase(Locale.ROOT);
        };
    }

    private static String singular(String name) {
        if (name.endsWith("ies")) {
            return name.substring(0, name.length() - 3) + "y";
        }
        if (name.endsWith("s") && !name.endsWith("ss")) {
            return name.substring(0, name.length() - 1);
        }
        return name;
    }
}
