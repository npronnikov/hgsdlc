package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Таблица маршрутов журнала действий: по методу и шаблону пути решает, каким типом
 * записывать запрос, и выводит имя действия из пути ({@code run_schedules.pause}).
 */
public final class UserActivityRoutes {

    public enum Kind {
        /** Не записывать: у этой точки явный захват в сервисе. */
        SKIP,
        MUTATION,
        SETTINGS,
        ASSISTANT_REQUEST,
        ASSISTANT_DECIDED,
        /** Чтение самого журнала: доступ к записям журнала протоколируется отдельным событием. */
        JOURNAL_ACCESS,
        /** Команда платформы рабочему узлу: записывается как действие администратора, объект — рабочий узел из тела. */
        WORKER_OPERATION
    }

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private static final String ADAPTERS = "projects/{}/external-gates/adapters";
    /** Команды рабочему узлу: последний сегмент — сама команда, глагол метода в имя действия не входит. */
    private static final Set<String> WORKER_OPERATIONS = Set.of(
            "runtime/server-state/workers/drain", "runtime/server-state/workers/shutdown",
            "runtime/server-state/workers/recovery/confirm");
    /** Тип сущности рабочего узла в журнале действий. */
    public static final String WORKER = "worker";
    private static final String SCHEDULE_TRIGGER = "run-schedules/{}/trigger";
    /** Решение по записи каталога на старом маршруте: {@code /api/skills/{id}/versions/{v}/approve}; тела у него нет. */
    public static final Set<String> LEGACY_CATALOGUE_DECISIONS = Set.of(
            "flows/{}/versions/{}/approve", "flows/{}/versions/{}/reject", "skills/{}/versions/{}/approve",
            "skills/{}/versions/{}/reject", "subagents/{}/versions/{}/approve", "subagents/{}/versions/{}/reject");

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

    public static boolean isMutating(String method) {
        return method != null && !SAFE_METHODS.contains(method.toUpperCase(Locale.ROOT));
    }

    private static final String JOURNAL_LIST = "/api/user-activity";

    /** Пути, чтение которых — не просмотр данных: вход, служебные и потоковые эндпоинты, сам журнал. */
    private static final List<String> VIEW_EXCLUDED_PREFIXES = List.of(
            "/api/auth/", "/api/health", "/api/system/", "/api/user-activity",
            "/api/assistant/events");

    /** Чтение данных, которое протоколируется как пассивная операция: всё, кроме исключений выше. */
    public static boolean isView(String method, String pattern) {
        return pattern != null && !isMutating(method) && pattern.startsWith("/api/")
                && VIEW_EXCLUDED_PREFIXES.stream().noneMatch(pattern::startsWith);
    }

    /**
     * Запросы POST, которые ничего не меняют: чтение данных, которому тело нужно на входе.
     * Проверки перед запуском вызываются при открытии страницы запуска, файл навыка — при открытии файла.
     */
    private static final Set<String> READ_THROUGH_POSTS = Set.of(
            "flows/validate", "settings/mcp-servers/render-preview", "projects/{}/mcp-servers/render-preview",
            "runs/model-preflight", "runs/mcp-preflight", "skills/{}/versions/{}/files/content");

    public static boolean isReadThrough(String method, String pattern) {
        return method != null && method.equalsIgnoreCase("POST") && READ_THROUGH_POSTS.contains(shape(pattern));
    }

    /** Имя просмотра: чтение через POST — без глагола изменения ({@code flows.validate}, не {@code flows.validate.create}). */
    public static String viewAction(String method, String pattern) {
        if (isReadThrough(method, pattern)) {
            return String.join(".", segments(pattern).stream().filter(segment -> !isVariable(segment))
                    .map(segment -> segment.replace('-', '_')).toList());
        }
        return action(method, pattern);
    }

    /** Чтение журнала, лога, файлов и переписки: шаблон пути → раздел; {@code runs/{}/file/raw} → {@code file}. */
    private static final Map<String, String> LOG_VIEWS = Map.ofEntries(
            Map.entry("runs/{}/audit", "audit"),
            Map.entry("runs/{}/audit/{}", "audit"),
            Map.entry("runs/{}/audit/count", "audit"),
            Map.entry("runs/{}/audit/query", "audit"),
            Map.entry("runs/{}/nodes/{}/log", "log"),
            Map.entry("runs/{}/file", "file"),
            Map.entry("runs/{}/file/raw", "file"),
            Map.entry("runs/{}/diff", "diff"),
            Map.entry("runs/{}/changes", "changes"),
            Map.entry("runs/{}/tree", "tree"),
            Map.entry("runs/{}/artifacts", "artifacts"),
            Map.entry("runs/{}/artifacts/{}/content", "artifacts"),
            Map.entry("gates/{}/changes", "changes"),
            Map.entry("gates/{}/chat", "chat"),
            Map.entry("gates/{}/chat/models", "chat"),
            Map.entry("gates/{}/diff", "diff"),
            Map.entry("gates/{}/clarification", "clarification"),
            Map.entry("runtime/gates/{}/review", "review"),
            Map.entry("runtime/gates/{}/review-comments", "review-comments"),
            Map.entry("assistant/conversations/{}/messages", "messages"),
            Map.entry("skills/{}/versions/{}/files", "files"),
            Map.entry("skills/{}/versions/{}/files/content", "file"),
            Map.entry("benchmark/runs/{}/cases/{}/evaluations/{}/log", "log"),
            Map.entry("app-logs/stream", "app-logs"));

    /** Что именно открыли: журнал или лог, раздел администрирования либо сущность и список. */
    public static String viewKind(String pattern) {
        if (LOG_VIEWS.containsKey(shape(pattern))) {
            return "log";
        }
        String rest = pattern.substring("/api/".length());
        if (rest.startsWith("settings/") || rest.startsWith("admin/") || rest.startsWith("gates/inbox")
                || (rest.startsWith("runtime/") && !rest.startsWith("runtime/gates/"))) {
            return "admin_section";
        }
        return "resource";
    }

    /** Раздел настроек платформы — первый буквальный сегмент после {@code settings}: {@code …/mcp-servers/{id}} → {@code mcp-servers}. */
    public static String settingsSection(String pattern) {
        List<String> segments = segments(pattern);
        return segments.size() > 1 && "settings".equals(segments.get(0)) ? segments.get(1) : null;
    }

    /** Раздел журнала или администрирования: для журнала — из таблицы, иначе последний буквальный сегмент пути. */
    public static String viewSection(String pattern) {
        String section = LOG_VIEWS.get(shape(pattern));
        if (section != null) {
            return section;
        }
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

    /** Изменения учётных записей: успех записывает служба, неудачу — перехватчик. */
    private static final String ACCOUNT_MANAGEMENT = "/api/admin/users";

    public static boolean isAccountManagement(String method, String pattern) {
        return pattern != null && isMutating(method) && pattern.startsWith(ACCOUNT_MANAGEMENT);
    }

    /** Адаптер внешнего гейта: успех и токен записывает служба, которой они известны, неудачу — перехватчик. */
    public static boolean isExternalGateAdapter(String method, String pattern) {
        if (pattern == null) {
            return false;
        }
        String shape = shape(pattern);
        return "POST".equalsIgnoreCase(method) && (shape.equals(ADAPTERS) || shape.equals(ADAPTERS + "/{}/callback-token/rotate"))
                || ("PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)) && shape.equals(ADAPTERS + "/{}");
    }

    /** Команда рабочему узлу: {@code POST /api/runtime/server-state/workers/drain}. */
    public static boolean isWorkerOperation(String method, String pattern) {
        return pattern != null && isMutating(method) && WORKER_OPERATIONS.contains(shape(pattern));
    }

    /**
     * Изменения, успех на которых записывает служба, а неудачу она же записывает не всегда:
     * запрос может быть отклонён до того, как до неё дойдёт (тело не разбирается, объекта нет).
     * Такой отказ пишет перехватчик — если служба не отметила, что записала его сама.
     */
    public static boolean isServiceCapturedMutation(String method, String pattern) {
        if (pattern == null || method == null) {
            return false;
        }
        String shape = shape(pattern);
        return "POST".equalsIgnoreCase(method)
                && (shape.equals("settings/api-keys") || shape.equals(SCHEDULE_TRIGGER));
    }

    /** Приём колбэка от внешней системы: маршрут открыт без входа, токен проверяет служба. */
    public static boolean isExternalGateCallback(String method, String pattern) {
        return pattern != null && method != null && "POST".equalsIgnoreCase(method)
                && shape(pattern).startsWith("external-gates/callback");
    }

    /** Ремонт каталога: перезаписывает записи каталога, сам ничего в настройках не меняя. */
    public static boolean isCatalogueRepair(String method, String pattern) {
        return pattern != null && method != null && "PUT".equalsIgnoreCase(method)
                && shape(pattern).equals("settings/catalog/repair");
    }

    /** Маршрут, чей ответ 200 сообщает и отказ ({@code ok: false}): исход знает служба, она и пишет успех. */
    public static boolean outcomeInResponseBody(String pattern) {
        return pattern != null && shape(pattern).equals(ADAPTERS + "/{}/test-connection");
    }

    public static Kind classify(String method, String pattern) {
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
        if (isExternalGateAdapter(verb, shape(pattern))) {
            return Kind.SKIP;
        }
        if (shape.equals("assistant/conversations/{}/chat")
                || shape.equals("assistant/conversations/{}/chat/stream")) {
            return Kind.ASSISTANT_REQUEST;
        }
        if (shape.equals("assistant/proposals/{}/decide")) {
            return Kind.ASSISTANT_DECIDED;
        }
        if (WORKER_OPERATIONS.contains(shape)) {
            return Kind.WORKER_OPERATION;
        }
        if (isCatalogueRepair(verb, shape(pattern))) {
            return Kind.MUTATION;
        }
        if (pattern.startsWith("/api/settings/")) {
            return Kind.SETTINGS;
        }
        return Kind.MUTATION;
    }

    /** {@code /api/run-schedules/{id}/pause} + POST → {@code run_schedules.pause}; {@code /api/projects} + POST → {@code projects.create}. */
    public static String action(String method, String pattern) {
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
        // команда рабочему узлу сама названа последним сегментом: …/workers/drain, а не …/drain.create
        if (WORKER_OPERATIONS.contains(shape(pattern))) {
            return base;
        }
        if (lastIsVariable) {
            return base + "." + verb(method);
        }
        if (lastLiteralAfterVariable) {
            return base;
        }
        return base + "." + verb(method);
    }

    /**
     * Имя действия там, где один маршрут служит противоположным операциям: созданию и обновлению
     * профиля запуска, включению и отключению сервера MCP, выдаче и снятию доступа product owner.
     * Направление берётся из разницы состояний; без неё (отказ, ошибка) остаётся имя маршрута.
     *
     * @param change детали изменения — {@code created}, {@code changes} — или null
     * @param existedBefore существовала ли сущность до запроса
     */
    @SuppressWarnings("unchecked")
    public static String namedAction(String method, String pattern, String action, Map<String, Object> change,
                              boolean existedBefore) {
        String shape = shape(pattern);
        Map<String, Object> changes = change != null && change.get("changes") instanceof Map<?, ?> map
                ? (Map<String, Object>) map : Map.of();
        if (shape.equals("projects/{}/launch-profiles")) {
            boolean created = change != null ? change.containsKey("created") : !existedBefore;
            return action + (created ? ".create" : ".update");
        }
        // создание по коллекции иначе неотличимо от имени самой коллекции
        if (shape.equals("projects/{}/mcp-servers") && "POST".equalsIgnoreCase(method)) {
            return action + ".create";
        }
        if (shape.endsWith("/mcp-servers/{}/enabled")) {
            Boolean enabled = after(changes, "enabled");
            return enabled == null ? action : action.replaceAll("\\.enabled$", enabled ? ".enable" : ".disable");
        }
        if (shape.endsWith("/product-owner-access")) {
            Boolean shared = after(changes, "shared_with_product_owner");
            return shared == null ? action : action + (shared ? ".grant" : ".revoke");
        }
        return action;
    }

    /** Значение поля после запроса, если оно логическое; null — поле в разнице нет или оно другого типа. */
    private static Boolean after(Map<String, Object> changes, String field) {
        return changes.get(field) instanceof Map<?, ?> change && change.get("new") instanceof Boolean value
                ? value : null;
    }

    /**
     * Тип сущности — последний буквальный сегмент перед первой переменной пути:
     * {@code /api/assistant/conversations/{id}/chat} → {@code conversation},
     * {@code /api/run-schedules/{id}/pause} → {@code run_schedule}. Для вложенного ресурса
     * проекта сущность — он сам: {@code /api/projects/{projectId}/mcp-servers/{id}} → {@code mcp_server}.
     */
    public static String entityType(String pattern) {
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
    public static boolean creates(String method, String pattern) {
        if (method == null || !"POST".equalsIgnoreCase(method)) {
            return false;
        }
        return action(method, pattern).endsWith(".create") || shape(pattern).endsWith("launch-profiles/{}/runs");
    }

    /**
     * Неудачное создание: сущности нет, а идентификатор в пути принадлежит тому, из чего её создавали, —
     * {@code launch-profiles/{profileId}/runs} относится к профилю запуска.
     */
    public static String createdFrom(String pattern) {
        List<String> segments = segments(pattern);
        for (int i = 2; i < segments.size(); i++) {
            if (isVariable(segments.get(i))) {
                // вложенный ресурс проекта зовётся так, как в таблице ресурсов: адаптер, а не «adapter»
                if (i >= 3 && !isVariable(segments.get(i - 2)) && segments.contains("projects")) {
                    String nested = nestedResourceType(segments.subList(i - 2, i));
                    if (nested != null) {
                        return nested;
                    }
                }
                return singular(segments.get(i - 1).replace('-', '_'));
            }
        }
        return null;
    }

    /** Шаблон без имён переменных: {@code /api/run-schedules/{scheduleId}/trigger} → {@code run-schedules/{}/trigger}. */
    public static String shape(String pattern) {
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
    public static String entityId(String pattern, Map<String, String> uriVariables) {
        String nested = entityId(uriVariables);
        return nested != null ? nested : "project".equals(entityType(pattern)) ? projectId(uriVariables) : null;
    }

    /**
     * Последняя переменная пути, кроме идентификатора проекта и версии записи каталога: у
     * {@code /a/{projectId}/b/{id}} это {@code {id}}. Версия — деталь события, а не его объект.
     */
    public static String entityId(Map<String, String> uriVariables) {
        if (uriVariables == null) {
            return null;
        }
        String found = null;
        for (Map.Entry<String, String> entry : uriVariables.entrySet()) {
            if (!isIdentifier(entry.getKey()) && entry.getValue() != null) {
                found = entry.getValue();
            }
        }
        return found;
    }

    private static boolean isIdentifier(String name) {
        String key = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return key.equals("projectid") || key.equals("version");
    }

    /** Удаление черновика записи каталога: {@code /api/flows/{flowId}/versions/{version}/draft}. */
    public static boolean isCatalogueDraftDeletion(String method, String pattern) {
        return method != null && "DELETE".equalsIgnoreCase(method) && pattern != null
                && CATALOGUE_DRAFTS.contains(shape(pattern));
    }

    private static final Set<String> CATALOGUE_DRAFTS = Set.of(
            "flows/{}/versions/{}/draft", "skills/{}/versions/{}/draft", "subagents/{}/versions/{}/draft");

    public static boolean isPublication(String pattern) {
        return pattern != null && pattern.startsWith("/api/publications/");
    }

    /** Последний сегмент шаблона пути: {@code …/versions/{version}/approve} → {@code approve}. */
    public static String lastSegment(String pattern) {
        int slash = pattern.lastIndexOf('/');
        return slash < 0 ? pattern : pattern.substring(slash + 1);
    }

    /**
     * Для заявки на публикацию сущность — сам сценарий, навык или субагент (первая переменная
     * пути), а не версия: изменение версии — это деталь события.
     */
    public static String publicationEntityId(String pattern, Map<String, String> uriVariables) {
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

    public static String projectId(Map<String, String> uriVariables) {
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
        // «processes» → «process», а не «processe»: у слов на -ss во множественном числе пишется -sses
        if (name.endsWith("sses")) {
            return name.substring(0, name.length() - 2);
        }
        if (name.endsWith("ies")) {
            return name.substring(0, name.length() - 3) + "y";
        }
        if (name.endsWith("s") && !name.endsWith("ss")) {
            return name.substring(0, name.length() - 1);
        }
        return name;
    }

    /** Параметры пути сопоставленного маршрута (projectId, id, …); пусто вне запроса MVC. */
    public static Map<String, String> uriVariables(HttpServletRequest request) {
        if (request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables) {
            Map<String, String> result = new LinkedHashMap<>();
            variables.forEach((key, value) -> {
                if (key != null) {
                    result.put(String.valueOf(key), value == null ? null : String.valueOf(value));
                }
            });
            return result;
        }
        return Map.of();
    }

}
