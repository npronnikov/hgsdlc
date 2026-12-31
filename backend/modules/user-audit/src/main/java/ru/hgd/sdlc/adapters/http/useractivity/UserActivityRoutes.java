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
        /** Вход по паролю: перехватчик пишет только удачный — отказ пишет служба входа, одной строкой. */
        AUTH_LOGIN,
        /** Выход: перехватчик пишет и удачный, и неудачный. */
        AUTH_LOGOUT,
        MUTATION,
        SETTINGS,
        ASSISTANT_REQUEST,
        ASSISTANT_DECIDED,
        /** Чтение самого журнала: доступ к записям журнала протоколируется отдельным событием. */
        JOURNAL_ACCESS,
        /** Команда платформы рабочему узлу: записывается как действие администратора, объект — рабочий узел из тела. */
        WORKER_OPERATION
    }

    /**
     * Решение журнала о запросе — один разбор метода и шаблона пути для всех, кто о нём спрашивает:
     * перехватчика, записи просмотров и проверки покрытия. Приоритет правил: готовое правило маршрута,
     * затем стандартное событие изменения для всякой новой команды изменения данных.
     * <p>
     * Вид события выбирает и обработчик разрешённых полей: у каждого вида он свой. {@code action} — имя
     * действия, которое выводит маршрут (у изменений, команд узлу и просмотров); у остальных видов его
     * называет не маршрут, а само событие. {@code exclusion} — причина исключения: почему вызов помеченного
     * метода журнал не пишет либо почему чтение не считается просмотром; null — исключения нет.
     */
    public record Decision(Kind kind, String action, boolean view, boolean connectionTest, String exclusion) {

        /** Пишет ли журнал событие этого запроса: действие контроллера, просмотр или доступ к журналу. */
        public boolean journaled() {
            return kind != Kind.SKIP || view;
        }
    }

    /** Журнал стоит только на {@code /api/**}: вне его о запросе решения нет. */
    public static final Decision OUTSIDE_API = new Decision(Kind.SKIP, null, false, false, null);

    /** Готовое правило маршрута; новой команде изменения данных — стандартное событие изменения. */
    public static Decision decide(String method, String pattern) {
        if (pattern == null || !pattern.startsWith("/api/")) {
            return OUTSIDE_API;
        }
        Kind kind = classify(method, pattern);
        boolean view = isReadThrough(method, pattern) || (!isMutating(method) && isView(method, pattern));
        boolean connectionTest = isConnectionTest(pattern);
        if (view) {
            return new Decision(kind, viewAction(method, pattern), true, false, null);
        }
        String action = kind == Kind.MUTATION || kind == Kind.WORKER_OPERATION ? action(method, pattern) : null;
        // чтение вне списка просмотров называет причину: новое чтение не пройдёт проверку покрытия молча
        String exclusion = view || isMutating(method) ? null : viewExclusion(pattern);
        return new Decision(kind, action, false, connectionTest, exclusion);
    }

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    private static final String ADAPTERS = "projects/{}/external-gates/adapters";
    /** Проверка связи с адаптером: успех и отказ приходят одним кодом ответа. */
    static final String CONNECTION_TEST = ADAPTERS + "/{}/test-connection";
    /** Команды рабочему узлу: последний сегмент — сама команда, глагол метода в имя действия не входит. */
    private static final Set<String> WORKER_OPERATIONS = Set.of(
            "runtime/server-state/workers/drain", "runtime/server-state/workers/shutdown",
            "runtime/server-state/workers/recovery/confirm");
    /** Тип сущности рабочего узла в журнале действий. */
    public static final String WORKER = "worker";
    private static final String SCHEDULE_TRIGGER = "run-schedules/{}/trigger";
    /**
     * Создание запуска человеком: четыре маршрута с разными именами действий (они — документированный
     * контракт сценариев интерфейса), но одним объектом и одним контекстом в событии.
     */
    private static final Set<String> RUN_CREATIONS = Set.of(
            "runs", "projects/{}/runs", "projects/{}/launch-profiles/{}/runs", "runs/launch");
    private static final String LAUNCH_PROFILE_RUN = "projects/{}/launch-profiles/{}/runs";
    /**
     * Маршруты, названные самой операцией: последний сегмент — её глагол, глагол метода в имя
     * не входит. Иначе неудачный запрос назывался бы созданием того, что не появилось.
     */
    private static final Set<String> SELF_NAMED_OPERATIONS = Set.of(
            "projects/{}/external-gates/adapters/{}/callback-token/rotate", "runs/purge");
    /** Виды записей каталога, у которых решение принимается по версии. */
    private static final Set<String> CATALOGUE_KINDS = Set.of("flow", "skill", "subagent");
    private static final Set<String> VERSION_DECISIONS = Set.of("approve", "retry", "reject", "withdraw");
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
    /** Вход и выход по паролю: их итог знает только ответ, событие пишет перехватчик. */
    public static final String AUTH_LOGIN = "/api/auth/login";
    public static final String AUTH_LOGOUT = "/api/auth/logout";
    /** Карточка записи журнала ({@code /api/user-activity/{eventId}}): чтение доступа к записям, как список. */
    public static final String JOURNAL_CARD = "user-activity/{}";
    /** Субъекты журнала для выбора фильтра: тот же доступ к записям, не просмотр ресурса. */
    public static final String JOURNAL_ACTORS = "user-activity/actors";

    /**
     * Чтение записывается как просмотр только по этому списку (форма маршрута — {@link #shape}): содержимое
     * запуска и гейта, переписка, доказательства бенчмарка, исходник записи каталога, карточка проекта и
     * поток журнала приложения. Списки, справочники и опрашиваемое состояние журнал не пишет.
     */
    public static final Set<String> VIEW_ROUTES = Set.of(
            "runs/{}/file", "runs/{}/file/raw", "runs/{}/diff", "runs/{}/changes", "runs/{}/tree",
            "runs/{}/artifacts", "runs/{}/artifacts/{}/content", "runs/{}/audit/{}", "runs/{}/audit/query", "runs/{}/events",
            "gates/{}/artifacts/{}/download", "gates/{}/changes", "gates/{}/diff", "gates/{}/chat", "gates/{}/clarification",
            "runtime/gates/{}/review", "runtime/gates/{}/review-comments", "gates/{}/review-comments",
            "assistant/conversations/{}/messages", "benchmark/runs/{}/cases/{}/evaluations/{}/log",
            "benchmark/runs/{}/report", "benchmark/baskets/{}",
            "flows/{}", "flows/{}/versions/{}", "skills/{}", "skills/{}/versions/{}", "skills/{}/versions/{}/files",
            "subagents/{}", "subagents/{}/versions/{}", "projects/{}", "app-logs/stream");
    /** Чтение — список, поиск или справочник: страница подгружает и обновляет его опросом. */
    public static final String NOT_VIEW_LIST = "list_or_lookup";
    /** Состояние работы или задачи: консоль опрашивает его, пока работа идёт. */
    public static final String NOT_VIEW_POLLED = "polled_state";
    /** Служебное чтение без данных установки: здоровье, версия, вход, возможности. */
    public static final String NOT_VIEW_SERVICE = "service_without_data";
    /** Сам журнал и его настройки: читаются своей точкой захвата. */
    public static final String NOT_VIEW_JOURNAL = "journal_own_rule";

    /** Чтение вне {@link #VIEW_ROUTES} — с причиной; новое чтение не проходит тест покрытия, пока не отнесено. */
    private static final Map<String, String> NOT_VIEWS = notViews();

    private static Map<String, String> notViews() {
        Map<String, String> excluded = new LinkedHashMap<>();
        exclude(excluded, NOT_VIEW_LIST,
                "projects", "rules", "flows", "flows/query", "skills", "skills/query", "skills/tags", "skills/pending-publication",
                "subagents", "subagents/query", "subagents/tags", "subagents/pending-publication", "skill-templates/{}",
                "flows/{}/versions", "skills/{}/versions", "subagents/{}/versions",
                "runs", "runs/count", "runs/creators", "runs/debug", "runs/external-gate-preflight",
                "projects/{}/runs", "projects/{}/launch-profiles", "projects/{}/launch-profiles/{}", "launch-profiles",
                "launch-profiles/search", "projects/{}/mcp-servers", "projects/{}/mcp-servers/{}",
                "projects/{}/external-gates/adapters", "projects/{}/external-gates/adapters/callback-info",
                "projects/{}/external-gates/adapters/{}", "projects/{}/webhooks/outbound", "projects/{}/webhooks/outbound/{}",
                "projects/{}/webhooks/settings", "projects/{}/publication-templates", "projects/{}/rules",
                "projects/{}/rules/templates/{}", "projects/{}/commit-settings", "run-schedules", "run-schedules/{}",
                "teams", "teams/{}", "admin/users", "admin/teams", "publications/requests", "publications/jobs",
                "publications/requests/{}/jobs", "publications/{}", "gates/inbox", "gates/{}", "gates/{}/chat/models",
                "gates/{}/commands/{}", "external-gates/providers", "external-gates/executions/{}/exchanges",
                "benchmark/benchmarks", "benchmark/benchmarks/registry", "benchmark/benchmarks/{}",
                "benchmark/judge-defaults", "benchmark/projects/{}/sources", "benchmark/runs",
                "assistant/capabilities", "assistant/chat/models", "assistant/conversations",
                "assistant/conversations/{}/chat/models", "assistant/proposals", "assistant/proposals/pending",
                "analytics/members/runs", "analytics/options", "analytics/projects/{}/autonomy", "analytics/teams",
                "overview", "product-pipeline/flows",
                "settings/mcp-servers", "settings/mcp-servers/{}", "settings/scm-providers", "settings/scm-providers/{}",
                "settings/api-keys", "settings/jobs", "settings/jobs/history", "settings/jobs/history/{}/deliveries",
                "runtime/server-state/workers", "runtime/server-state/metrics", "runtime/workspace-cleanup",
                "runtime/workspace-cleanup/log", "runtime/workspace-cleanup/queue", "runtime/acp/processes",
                "runtime/gates/{}/permissions", "auth/role-catalog");
        exclude(excluded, NOT_VIEW_POLLED,
                "runs/{}", "runs/{}/nodes", "runs/{}/nodes/{}/log", "runs/{}/audit", "runs/{}/audit/count",
                "runs/{}/gates", "runs/{}/gates/current", "runs/{}/external-gates", "runs/{}/pr-states",
                "runs/{}/outbound-records", "runs/{}/launch-params", "runs/{}/failure-snapshots",
                "runs/{}/failure-snapshots/availability", "runs/{}/failure-snapshots/by-request/{}",
                "runs/{}/failure-snapshots/latest", "runs/{}/debug-continuation/options",
                "runs/{}/debug-continuations/current", "settings/coding-agent/check/{}", "events/runs", "assistant/events",
                "benchmark/baskets/{}/cases/{}/health", "benchmark/runs/{}", "benchmark/runs/{}/cases/{}");
        exclude(excluded, NOT_VIEW_SERVICE,
                "health", "system/version", "auth/me", "auth/config", "settings/first-run", "settings/runtime",
                "settings/runtime/agent-command", "settings/publish-modes", "settings/coding-agent/models");
        exclude(excluded, NOT_VIEW_JOURNAL, "user-activity", "user-activity/summary", "user-activity/export",
                JOURNAL_CARD, JOURNAL_ACTORS, "settings/user-activity");
        return Map.copyOf(excluded);
    }

    private static void exclude(Map<String, String> excluded, String reason, String... shapes) {
        for (String shape : shapes) {
            excluded.put(shape, reason);
        }
    }

    private static final String EXTERNAL_V1 = "/api/external/v1/";

    // External reads of a log or a form are deliberate content requests. The UI polls these paths continuously.
    private static final Set<String> EXTERNAL_CONTENT = Set.of("runs/{}/nodes/{}/log", "gates/{}");
    private static final Set<String> EXTERNAL_REVIEW = Set.of(
            "gates/{}/start-review", "gates/{}/review-comments", "gates/{}/review-decision");

    private static boolean externalContent(String pattern) {
        return pattern != null && pattern.startsWith(EXTERNAL_V1) && EXTERNAL_CONTENT.contains(shape(pattern));
    }

    /** Просмотр: GET или HEAD по маршруту из {@link #VIEW_ROUTES}. */
    public static boolean isView(String method, String pattern) {
        return pattern != null && ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))
                && (VIEW_ROUTES.contains(shape(pattern)) || externalContent(pattern));
    }

    /** Почему чтение по этому маршруту журнал не пишет; null — маршрут не классифицирован (новый). */
    public static String viewExclusion(String pattern) {
        return pattern == null || !pattern.startsWith("/api/") || externalContent(pattern) ? null : NOT_VIEWS.get(shape(pattern));
    }

    /** Формы чтения вне списка просмотров — с их причиной. */
    public static Map<String, String> viewExclusions() {
        return NOT_VIEWS;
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
            Map.entry("gates/{}/review-comments", "review-comments"),
            Map.entry("assistant/conversations/{}/messages", "messages"),
            Map.entry("skills/{}/versions/{}/files", "files"),
            Map.entry("skills/{}/versions/{}/files/content", "file"),
            Map.entry("benchmark/runs/{}/cases/{}/evaluations/{}/log", "log"),
            Map.entry("app-logs/stream", "app-logs"));

    /** Что именно открыли: журнал, лог, файл или переписка ({@code log}) либо запись и её содержимое ({@code resource}). */
    public static String viewKind(String pattern) {
        return LOG_VIEWS.containsKey(shape(pattern)) || externalContent(pattern) ? "log" : "resource";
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

    /** Изменения учётных записей: успех и неудачу записывает перехватчик. */
    private static final String ACCOUNT_MANAGEMENT = "/api/admin/users";

    public static boolean isAccountManagement(String method, String pattern) {
        return pattern != null && isMutating(method) && pattern.startsWith(ACCOUNT_MANAGEMENT);
    }

    /** Определение команды (создание, изменение): действие администратора — как состав и роли в ней. */
    private static final String TEAM_MANAGEMENT = "/api/admin/teams";

    public static boolean isTeamManagement(String method, String pattern) {
        return pattern != null && isMutating(method) && pattern.startsWith(TEAM_MANAGEMENT);
    }

    /**
     * Ротация callback-токена адаптера внешнего гейта — команда, а не изменение адаптера: состояние
     * адаптера она не меняет.
     */
    public static boolean isAdapterTokenRotation(String method, String pattern) {
        return pattern != null && isMutating(method)
                && shape(pattern).equals(ADAPTERS + "/{}/callback-token/rotate");
    }

    /**
     * Команды раздела настроек, которые ничего не меняют и сущности не имеют (проверка агента
     * написания кода запускает процесс на рабочем узле с заданными учётными данными).
     */
    private static final Set<String> SETTINGS_COMMANDS = Set.of("settings/coding-agent/check");

    /** Команда рабочему узлу: {@code POST /api/runtime/server-state/workers/drain}. */
    public static boolean isWorkerOperation(String method, String pattern) {
        return pattern != null && isMutating(method) && WORKER_OPERATIONS.contains(shape(pattern));
    }

    /**
     * Ручной запуск расписания — команда, а не изменение расписания: событие пишет перехватчик
     * (одно на запрос, с актёром, сессией и кодом ответа), а служба запуска вручает ему факты.
     */
    /** Вход или выход по паролю: событие по итогу запроса пишет перехватчик. */
    public static boolean isAuth(String method, String pattern) {
        return pattern != null && method != null && "POST".equalsIgnoreCase(method)
                && (AUTH_LOGIN.equals(pattern) || AUTH_LOGOUT.equals(pattern));
    }

    public static boolean isScheduleTrigger(String method, String pattern) {
        return method != null && pattern != null && "POST".equalsIgnoreCase(method) && shape(pattern).equals(SCHEDULE_TRIGGER);
    }

    /** Создание запуска человеком: консоль запуска, интерфейс продукта, профиль запуска или внешний API. */
    public static boolean isRunCreation(String method, String pattern) {
        return method != null && pattern != null && "POST".equalsIgnoreCase(method) && RUN_CREATIONS.contains(shape(pattern));
    }

    /**
     * Идентификатор запуска в пути — переменная сразу за сегментом {@code runs}:
     * {@code runs/{runId}/nodes/{nodeExecutionId}/log}, {@code benchmark/runs/{id}/cases/{caseId}/…}.
     * Порядок ключей в карте переменных не гарантирован, поэтому запуск называется по шаблону, а не
     * «последней переменной»: у вложенного маршрута последняя бывает не запуском.
     */
    public static String runId(String pattern, Map<String, String> uriVariables) {
        String variable = runIdVariable(pattern);
        return variable == null || uriVariables == null ? null : uriVariables.get(variable);
    }

    /** Имя переменной пути, которой назван запуск (см. {@link #runId}); null — маршрут не вложен в запуск. */
    public static String runIdVariable(String pattern) {
        if (pattern == null) {
            return null;
        }
        List<String> segments = segments(pattern);
        for (int i = 0; i + 1 < segments.size(); i++) {
            if (segments.get(i).equals("runs") && isVariable(segments.get(i + 1))) {
                return segments.get(i + 1).substring(1, segments.get(i + 1).length() - 1);
            }
        }
        return null;
    }

    /** Профиль, из которого запускают: {@code /api/projects/{projectId}/launch-profiles/{profileId}/runs}. */
    public static String launchProfileId(String pattern, Map<String, String> uriVariables) {
        return pattern != null && uriVariables != null && shape(pattern).equals(LAUNCH_PROFILE_RUN)
                ? uriVariables.get("profileId") : null;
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

    /**
     * Проверка связи с адаптером: её ответ 200 приходит и при отказе ({@code ok: false}), исход называет
     * только тело — по коду ответа журнал его не различает.
     */
    public static boolean isConnectionTest(String pattern) {
        return pattern != null && shape(pattern).equals(CONNECTION_TEST);
    }

    public static Kind classify(String method, String pattern) {
        if (pattern == null) {
            return Kind.SKIP;
        }
        String verb = method == null ? "" : method.toUpperCase(Locale.ROOT);
        if (!isMutating(verb)) {
            // чтение журнала — не просмотр ресурса, а доступ к записям: список, карточка записи и субъекты фильтра;
            // у сводки и выгрузки свой захват
            String shape = shape(pattern);
            return JOURNAL_LIST.equals(pattern) || JOURNAL_CARD.equals(shape) || JOURNAL_ACTORS.equals(shape)
                    ? Kind.JOURNAL_ACCESS : Kind.SKIP;
        }
        if (AUTH_LOGIN.equals(pattern) && "POST".equalsIgnoreCase(verb)) {
            return Kind.AUTH_LOGIN;
        }
        if (AUTH_LOGOUT.equals(pattern) && "POST".equalsIgnoreCase(verb)) {
            return Kind.AUTH_LOGOUT;
        }
        // отказ входа пишет факт службы входа, вход по токену провайдера и его отказы — цепочка
        // безопасности; настройки журнала пишет его служба настроек
        if (pattern.startsWith("/api/auth/") || pattern.startsWith("/api/settings/user-activity")) {
            return Kind.SKIP;
        }
        // имена переменных пути в сравнении не участвуют: у расписания в пути {scheduleId}
        String shape = shape(pattern);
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
        String shape = shape(pattern);
        if (pattern.startsWith(EXTERNAL_V1) && EXTERNAL_REVIEW.contains(shape)) {
            return "runtime." + base;
        }
        // команда рабочему узлу сама названа последним сегментом: …/workers/drain, а не …/drain.create
        if (WORKER_OPERATIONS.contains(shape)) {
            return base;
        }
        // операция сама названа последним сегментом (…/callback-token/rotate, runs/purge): глагол метода
        // в имя не входит — иначе неудачный запрос назывался бы созданием того, что не появилось
        if (SELF_NAMED_OPERATIONS.contains(shape)) {
            return base;
        }
        // сохранение шаблонов публикации и сброс их к исходному — разные операции одного маршрута
        if (shape.equals("projects/{}/publication-templates") && isMutating(method)) {
            return base + ("DELETE".equalsIgnoreCase(method) ? ".reset" : "." + verb(method));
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
     * Направление называет тело запроса ({@code expected_resource_version}, {@code enabled},
     * {@code shared_with_product_owner}); без него (отказ до службы, тело не прочитано) остаётся имя маршрута.
     *
     * @param details факты тела запроса или пустая карта
     */
    @SuppressWarnings("unchecked")
    public static String namedAction(String method, String pattern, String action, Map<String, Object> details) {
        String shape = shape(pattern);
        Map<String, Object> facts = details == null ? Map.of() : details;
        if (shape.equals("projects/{}/launch-profiles")) {
            // создание не называет версии, от которой сохраняют: её нет либо она нулевая
            boolean created = !(facts.get("expected_resource_version") instanceof Number version) || version.longValue() == 0L;
            return action + (created ? ".create" : ".update");
        }
        // создание по коллекции иначе неотличимо от имени самой коллекции
        if (shape.equals("projects/{}/mcp-servers") && "POST".equalsIgnoreCase(method)) {
            return action + ".create";
        }
        if (shape.endsWith("/mcp-servers/{}/enabled")) {
            Boolean enabled = facts.get("enabled") instanceof Boolean value ? value : null;
            return enabled == null ? action : action.replaceAll("\\.enabled$", enabled ? ".enable" : ".disable");
        }
        if (shape.endsWith("/product-owner-access")) {
            Boolean shared = facts.get("shared_with_product_owner") instanceof Boolean value ? value : null;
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
        if (pattern != null && pattern.startsWith(EXTERNAL_V1) && uriVariables != null
                && shape(pattern).equals("gates/{}/artifacts/{}/download")) {
            return uriVariables.get("gateId");
        }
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

    /**
     * Метод запроса в имени действия события. Всё вне стандартных методов — одно слово: имя метода
     * выбирает клиент, и иначе каждый новый токен метода становился бы новым именем действия.
     */
    public static String httpVerb(String method) {
        if (method == null) {
            return "other";
        }
        return switch (method.toUpperCase(Locale.ROOT)) {
            case "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "TRACE" -> method.toLowerCase(Locale.ROOT);
            default -> "other";
        };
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
