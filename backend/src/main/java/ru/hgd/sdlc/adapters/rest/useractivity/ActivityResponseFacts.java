package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Факты ответа, которые нужны журналу действий: сколько записей вернул список и идентификатор
 * созданной сущности. Тело ответа в журнал не попадает — только число и идентификатор.
 * Собираются в advice ответа и читаются перехватчиком, когда ответ уже записан.
 */
public final class ActivityResponseFacts {

    static final String RECORDS_NUMBER_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".recordsNumber";
    static final String CREATED_ID_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".createdId";
    static final String VERSION_ATTRIBUTE = ActivityResponseFacts.class.getName() + ".version";

    private static final Map<String, Optional<Method>> ACCESSORS = new ConcurrentHashMap<>();

    private ActivityResponseFacts() {
    }

    public static void capture(HttpServletRequest request, Object body) {
        if (body == null || body instanceof CharSequence || body instanceof Number || body instanceof Boolean
                || body instanceof byte[]) {
            return;
        }
        if (body instanceof Map<?, ?> map) {
            // ответ-словарь (профиль запуска): идентификатор лежит в поле id
            if (map.get("id") != null) {
                request.setAttribute(CREATED_ID_ATTRIBUTE, String.valueOf(map.get("id")));
            }
            return;
        }
        if (body instanceof Collection<?> collection) {
            request.setAttribute(RECORDS_NUMBER_ATTRIBUTE, collection.size());
            return;
        }
        Method items = accessor(body.getClass(), "items");
        if (items == null) {
            items = accessor(body.getClass(), "events");
        }
        if (items != null) {
            Object value = invoke(items, body);
            if (value instanceof Collection<?> collection) {
                request.setAttribute(RECORDS_NUMBER_ATTRIBUTE, collection.size());
            }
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
    }

    /** Версия, которую ответ вернул для сохранённой записи каталога. */
    public static String version(HttpServletRequest request) {
        return request.getAttribute(VERSION_ATTRIBUTE) instanceof String version ? version : null;
    }

    /** Число записей, которое вернул список, или null — если ответ не список. */
    public static Integer recordsNumber(HttpServletRequest request) {
        return request.getAttribute(RECORDS_NUMBER_ATTRIBUTE) instanceof Integer number ? number : null;
    }

    /** Идентификатор, который ответ вернул для созданной сущности. */
    public static String createdId(HttpServletRequest request) {
        return request.getAttribute(CREATED_ID_ATTRIBUTE) instanceof String id ? id : null;
    }

    /** Значение беспараметрического метода {@code name()} (или {@code getName()}) либо null. */
    static Object read(Object target, String name) {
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
