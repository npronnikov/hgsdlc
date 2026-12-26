package ru.hgd.sdlc.adapters.http.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Факты ответа, которые нужны журналу действий: сколько записей вернул список, идентификаторы
 * показанных записей (последние {@value AuditJournalDefaults.Sanitizer#MAX_SHOWN_IDS}) и идентификатор созданной сущности.
 * Тело ответа в журнал не попадает — только числа и идентификаторы.
 * Собираются в advice ответа и читаются перехватчиком, когда ответ уже записан.
 */
public final class ActivityResponseFacts {

    public static final String RECORDS_NUMBER_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".recordsNumber";
    public static final String CREATED_ID_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".createdId";
    public static final String VERSION_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".version";
    public static final String REPAIR_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".catalogueRepair";
    public static final String SHOWN_IDS_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".shownIds";
    /** Именованные списки внутри объекта ответа (воркеры, роли, задачи): имя списка → идентификаторы показанных записей. */
    public static final String SHOWN_LISTS_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".shownLists";
    /** Общее число записей выборки, которое назвал ответ страницы по номеру ({@code total}); без него — пусто. */
    public static final String TOTAL_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".total";
    /** Ответ входа называет вошедшую учётную запись — актёра события входа. */
    public static final String LOGIN_ACCOUNT_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".loginAccount";
    /** Токен выданной сессии: живёт в запросе, чтобы событию достался только его отпечаток. */
    private static final String LOGIN_TOKEN_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".loginToken";
    /** Поля, которыми запись списка называет себя, в порядке предпочтения. */
    private static final List<String> IDENTIFIERS = List.of(
            "id", "runId", "gateId", "flowId", "skillId", "subagentId", "key", "workerId", "code", "modelId", "seq",
            // последнее средство: у системных задач и видов провайдеров иных идентификаторов нет
            "type", "name");
    /** Совсем последнее средство: у состояния pull request и файла навыика есть только алиас или путь. */
    private static final List<String> IDENTIFIERS_OF_LAST_RESORT = List.of("alias", "path");
    /** Списки простых строк, где строка сама — идентификатор (логины авторов запусков); прочие строки — не сущности. */
    private static final List<String> SCALAR_IDENTIFIER_ROUTES = List.of("/api/runs/creators");
    private static final String CATALOGUE_REPAIR = "/api/settings/catalog/repair";
    /** Коды причины отказа проверки связи, которые журнал хранит: те, что называет служба адаптеров. */
    private static final Set<String> CONNECTION_TEST_CODES = Set.of("AUTH_FAILURE", "JOB_NOT_FOUND", "UNEXPECTED_RESPONSE", "UNREACHABLE");
    /** Код отказа проверки связи, которого служба не назвала или назвала незнакомый. */
    private static final String CONNECTION_TEST_FAILED = "CONNECTION_FAILED";
    private static final String CONNECTION_TEST_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".connectionTest";
    /** Числа результата ремонта каталога: что сделано, без путей и текстов ошибок. */
    private static final List<String> REPAIR_COUNTS = List.of(
            "scannedSkills", "scannedSubagents", "scannedFlows", "inserted", "updated", "skipped");

    private static final Map<String, Optional<Method>> ACCESSORS = new ConcurrentHashMap<>();

    private ActivityResponseFacts() {
    }

    public static void capture(HttpServletRequest request, Object body) {
        if (body == null || body instanceof CharSequence || body instanceof Number || body instanceof Boolean
                || body instanceof byte[]) {
            return;
        }
        if (UserActivityRoutes.AUTH_LOGIN.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))) {
            captureLogin(request, body);
        }
        if (body instanceof Map<?, ?> map) {
            // ответ-словарь (профиль запуска): идентификатор лежит в поле id
            if (map.get("id") != null) {
                request.setAttribute(CREATED_ID_ATTRIBUTE, String.valueOf(map.get("id")));
            }
            rememberNamedLists(request, body);
            return;
        }
        if (body instanceof Collection<?> collection) {
            request.setAttribute(RECORDS_NUMBER_ATTRIBUTE, collection.size());
            rememberShown(request, collection);
            return;
        }
        rememberNamedLists(request, body);
        Method items = accessor(body.getClass(), "items");
        if (items == null) {
            items = accessor(body.getClass(), "events");
        }
        if (items != null) {
            Object value = invoke(items, body);
            if (value instanceof Collection<?> collection) {
                request.setAttribute(RECORDS_NUMBER_ATTRIBUTE, collection.size());
                rememberShown(request, collection);
            }
        }
        // страница по номеру называет общее число записей выборки: сколько строк доступлено, а не только показано
        if (read(body, "total") instanceof Number total) {
            request.setAttribute(TOTAL_ATTRIBUTE, total.longValue());
        }
        // ответ создания запуска называет идентификатор run_id
        Object createdId = read(body, "id");
        if (createdId == null) {
            createdId = read(body, "runId");
        }
        if (createdId != null) {
            request.setAttribute(CREATED_ID_ATTRIBUTE, String.valueOf(createdId));
        }
        // версия записи каталога: сущность в адресе — ключ (flowId), новая версия есть только в ответе
        Object version = read(body, "version");
        if (version instanceof CharSequence || version instanceof Number) {
            request.setAttribute(VERSION_ATTRIBUTE, String.valueOf(version));
        }
        captureCatalogueRepair(request, body);
        captureConnectionTest(request, body);
    }

    /**
     * Проверка связи с адаптером: ответ 200 приходит и при отказе, исход называет только тело.
     * В журнал уходят сам исход и разрешённый код причины отказа; текст отказа не уходит — в нём бывает
     * адрес внешней системы.
     */
    private static void captureConnectionTest(HttpServletRequest request, Object body) {
        if (!(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern)
                || !UserActivityRoutes.isConnectionTest(pattern) || !(read(body, "ok") instanceof Boolean ok)) {
            return;
        }
        String code = null;
        if (!ok) {
            // код причины хранится только из набора, который называет служба адаптеров; прочий читается как «не удалась»
            code = read(body, "code") instanceof String reason && CONNECTION_TEST_CODES.contains(reason)
                    ? reason : CONNECTION_TEST_FAILED;
        }
        request.setAttribute(CONNECTION_TEST_ATTRIBUTE, new ConnectionTest(ok, code));
    }

    /** Исход проверки связи с адаптером; null — это не её маршрут либо тело исход не назвало. */
    public static ConnectionTest connectionTest(HttpServletRequest request) {
        return request.getAttribute(CONNECTION_TEST_ATTRIBUTE) instanceof ConnectionTest test ? test : null;
    }

    /** Удалась ли проверка связи и с каким разрешённым кодом причины она не удалась. */
    public record ConnectionTest(boolean ok, String code) {
    }

    /** Вошедшая учётная запись ответа входа; null — ответ её не называет. */
    public static String loggedInUsername(HttpServletRequest request) {
        return request.getAttribute(LOGIN_ACCOUNT_ATTRIBUTE) instanceof String username ? username : null;
    }

    /** Токен выданной сессии: только чтобы событие входа узнало сессию по отпечатку; в журнал не пишется. */
    public static String loginToken(HttpServletRequest request) {
        return request.getAttribute(LOGIN_TOKEN_ATTRIBUTE) instanceof String token ? token : null;
    }

    private static void captureLogin(HttpServletRequest request, Object body) {
        if (read(body, "user") instanceof Object user && read(user, "username") instanceof CharSequence username && !username.toString().isBlank()) {
            request.setAttribute(LOGIN_ACCOUNT_ATTRIBUTE, username.toString());
        }
        if (read(body, "token") instanceof CharSequence token) {
            request.setAttribute(LOGIN_TOKEN_ATTRIBUTE, token.toString());
        }
    }

    /** Ремонт каталога: исход виден только в теле ответа 200 — статус, режим и числа, без путей и текстов ошибок. */
    private static void captureCatalogueRepair(HttpServletRequest request, Object body) {
        if (!CATALOGUE_REPAIR.equals(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))) {
            return;
        }
        Map<String, Object> facts = new LinkedHashMap<>();
        Object status = read(body, "status");
        if (!(status instanceof String repairStatus)) {
            return;
        }
        facts.put("repair_status", repairStatus);
        if (read(body, "mode") instanceof String mode && !mode.isBlank()) {
            facts.put("mode", mode);
        }
        for (String counter : REPAIR_COUNTS) {
            if (read(body, counter) instanceof Number number) {
                facts.put(snakeCase(counter), number);
            }
        }
        if (read(body, "errors") instanceof Collection<?> errors) {
            facts.put("errors_number", errors.size());
        }
        request.setAttribute(REPAIR_ATTRIBUTE, new CatalogueRepair(Map.copyOf(facts)));
    }

    public static CatalogueRepair catalogueRepair(HttpServletRequest request) {
        return request.getAttribute(REPAIR_ATTRIBUTE) instanceof CatalogueRepair repair ? repair : null;
    }

    public record CatalogueRepair(Map<String, Object> facts) {
        public String status() {
            return String.valueOf(facts.get("repair_status"));
        }
    }

    private static String snakeCase(String name) {
        StringBuilder snake = new StringBuilder();
        for (char letter : name.toCharArray()) {
            if (Character.isUpperCase(letter)) {
                snake.append('_').append(Character.toLowerCase(letter));
            } else {
                snake.append(letter);
            }
        }
        return snake.toString();
    }

    /** Версия, которую ответ вернул для сохранённой записи каталога. */
    public static String version(HttpServletRequest request) {
        return request.getAttribute(VERSION_ATTRIBUTE) instanceof String version ? version : null;
    }

    /**
     * Идентификаторы показанных записей — последние {@value AuditJournalDefaults.Sanitizer#MAX_SHOWN_IDS}: список читают сверху
     * и дозагружают, поэтому хвост говорит, что открыто последним. Идентификатор записи — первое
     * из полей {@value #IDENTIFIERS}, которое запись называет: у большинства {@code id}, у запусков
     * {@code runId}, у записей каталога {@code flowId} / {@code skillId} / {@code subagentId},
     * у строк самого журнала — номер {@code seq}. Пусто, если у записей нет идентификаторов.
     */
    @SuppressWarnings("unchecked")
    public static List<String> shownIds(HttpServletRequest request) {
        return request.getAttribute(SHOWN_IDS_ATTRIBUTE) instanceof List<?> ids ? (List<String>) ids : List.of();
    }

    /** Именованные списки показанных записей внутри объекта ответа; пусто, если их нет. */
    @SuppressWarnings("unchecked")
    public static Map<String, List<String>> shownLists(HttpServletRequest request) {
        return request.getAttribute(SHOWN_LISTS_ATTRIBUTE) instanceof Map<?, ?> lists ? (Map<String, List<String>>) lists : Map.of();
    }

    private static void rememberShown(HttpServletRequest request, Collection<?> collection) {
        List<String> ids = identifiersOf(collection);
        if (ids.isEmpty() && request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern
                && SCALAR_IDENTIFIER_ROUTES.contains(pattern)) {
            // список логинов: строка сама — идентификатор
            ids = collection.stream().filter(String.class::isInstance).map(String.class::cast).toList();
        }
        if (!ids.isEmpty()) {
            request.setAttribute(SHOWN_IDS_ATTRIBUTE, tail(ids));
        }
    }

    /** Идентификаторы записей списка — пусто, если элементы не записи или не называют себя. */
    private static List<String> identifiersOf(Collection<?> collection) {
        List<String> ids = new java.util.ArrayList<>();
        for (Object item : collection) {
            String id = identifierOf(item);
            if (id == null) {
                return List.of();
            }
            ids.add(id);
        }
        return ids;
    }

    /** Списки внутри свойств объекта ответа: имя свойства → хвост идентификаторов его записей. */
    private static void rememberNamedLists(HttpServletRequest request, Object body) {
        Map<String, List<String>> lists = new LinkedHashMap<>();
        if (body instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                putNamedList(lists, String.valueOf(entry.getKey()), entry.getValue());
            }
        } else if (body != null) {
            for (Method accessor : body.getClass().getDeclaredMethods()) {
                if (accessor.getParameterCount() != 0 || accessor.getReturnType() == void.class
                        || !java.lang.reflect.Modifier.isPublic(accessor.getModifiers())) {
                    continue;
                }
                if (accessor.trySetAccessible()) {
                    putNamedList(lists, accessor.getName(), invoke(accessor, body));
                }
            }
        }
        if (!lists.isEmpty()) {
            request.setAttribute(SHOWN_LISTS_ATTRIBUTE, Map.copyOf(lists));
        }
    }

    private static void putNamedList(Map<String, List<String>> lists, String name, Object value) {
        if (name.equals("items") || name.equals("events") || !(value instanceof Collection<?> collection)) {
            return;
        }
        List<String> ids = identifiersOf(collection);
        if (!ids.isEmpty()) {
            lists.put(snakeCase(name), tail(ids));
        }
    }

    private static List<String> tail(List<String> ids) {
        return List.copyOf(ids.subList(Math.max(0, ids.size() - AuditJournalDefaults.Sanitizer.MAX_SHOWN_IDS), ids.size()));
    }

    /**
     * Идентификатор записи — то, чем она называет себя. Прежде всего поле {@code id}. У записи без него
     * первый компонент с именем идентификатора: записи ответа перечисляют свой идентификатор первым,
     * а ссылки на родителей ({@code runId}, {@code gateId}) — после. У словаря и обычного класса порядка
     * нет, поэтому берётся первое из полей {@value #IDENTIFIERS}, затем любое поле вида «…Id».
     * В последнюю очередь — {@value #IDENTIFIERS_OF_LAST_RESORT}. Null — запись не называет себя.
     */
    private static String identifierOf(Object item) {
        if (item == null) {
            return null;
        }
        String id = valueOf(item, "id");
        if (id != null) {
            return id;
        }
        if (item.getClass().isRecord()) {
            for (String field : fieldNames(item)) {
                if (isIdentifierName(field)) {
                    id = valueOf(item, field);
                    if (id != null) {
                        return id;
                    }
                }
            }
        } else {
            for (String field : IDENTIFIERS) {
                id = valueOf(item, field);
                if (id != null) {
                    return id;
                }
            }
            for (String field : fieldNames(item)) {
                if (isIdentifierName(field)) {
                    id = valueOf(item, field);
                    if (id != null) {
                        return id;
                    }
                }
            }
        }
        for (String field : IDENTIFIERS_OF_LAST_RESORT) {
            id = valueOf(item, field);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    /** Известное имя идентификатора (кроме последних средств) или поле вида «…Id» / «…_id». */
    private static boolean isIdentifierName(String field) {
        return IDENTIFIERS.subList(0, IDENTIFIERS.indexOf("type")).contains(field)
                || field.endsWith("Id") || field.endsWith("_id");
    }

    /** Значение поля записи: по акцессору, а у словаря — по ключу в верблюжьем и змеином виде. */
    private static String valueOf(Object item, String field) {
        Object id;
        if (item instanceof Map<?, ?> map) {
            Object camel = map.get(field);
            id = camel != null ? camel : map.get(snakeCase(field));
        } else {
            id = read(item, field);
        }
        return id == null ? null : String.valueOf(id);
    }

    /** Имена полей записи: компоненты записи, акцессоры обычного класса или ключи словаря. */
    private static List<String> fieldNames(Object item) {
        if (item instanceof Map<?, ?> map) {
            return map.keySet().stream().map(String::valueOf).toList();
        }
        if (item.getClass().isRecord()) {
            return java.util.Arrays.stream(item.getClass().getRecordComponents())
                    .map(java.lang.reflect.RecordComponent::getName).toList();
        }
        return java.util.Arrays.stream(item.getClass().getMethods())
                .filter(method -> method.getParameterCount() == 0 && method.getReturnType() != void.class
                        && !method.getDeclaringClass().equals(Object.class))
                .map(method -> method.getName().matches("^(get|is)[A-Z].*")
                        ? Character.toLowerCase(method.getName().charAt(method.getName().startsWith("get") ? 3 : 2))
                                + method.getName().substring((method.getName().startsWith("get") ? 3 : 2) + 1)
                        : method.getName())
                .toList();
    }

    /** Число записей, которое вернул список, или null — если ответ не список. */
    public static Integer recordsNumber(HttpServletRequest request) {
        return request.getAttribute(RECORDS_NUMBER_ATTRIBUTE) instanceof Integer number ? number : null;
    }

    /** Общее число записей выборки, которое назвал ответ, или null — ответ его не называет. */
    public static Long total(HttpServletRequest request) {
        return request.getAttribute(TOTAL_ATTRIBUTE) instanceof Long total ? total : null;
    }

    /** Идентификатор, который ответ вернул для созданной сущности. */
    public static String createdId(HttpServletRequest request) {
        return request.getAttribute(CREATED_ID_ATTRIBUTE) instanceof String id ? id : null;
    }

    /** Значение беспараметрического метода {@code name()} (или {@code getName()}) либо null. */
    public static Object read(Object target, String name) {
        if (target == null) {
            return null;
        }
        Method method = accessor(target.getClass(), name);
        return method == null ? null : invoke(method, target);
    }

    private static Method accessor(Class<?> type, String name) {
        return ACCESSORS.computeIfAbsent(type.getName() + "#" + name, ignored -> findAccessor(type, name)).orElse(null);
    }

    private static Optional<Method> findAccessor(Class<?> type, String name) {
        try {
            String getter = "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
            try {
                Method method = type.getMethod(name);
                method.trySetAccessible();
                return Optional.of(method);
            } catch (NoSuchMethodException ex) {
                try {
                    Method method = type.getMethod(getter);
                    method.trySetAccessible();
                    return Optional.of(method);
                } catch (NoSuchMethodException missing) {
                    return Optional.empty();
                }
            }
        } catch (SecurityException ex) {
            return Optional.empty();
        }
    }

    private static Object invoke(Method method, Object target) {
        try {
            return method.invoke(target);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }
}
