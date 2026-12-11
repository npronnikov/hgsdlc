package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * «Было — стало» для изменения сущности. Состояние до запроса читается в preHandle, пока
 * контроллер ничего не менял; состояние после — когда ответ уже записан и транзакция операции
 * закончилась. Из двух состояний остаётся разница по полям; создание несёт состояние после,
 * удаление — состояние до. Отказ чтения никогда не мешает операции и самому событию.
 */
@Component
public class ActivityEntityChanges {

    private static final Logger log = LoggerFactory.getLogger(ActivityEntityChanges.class);
    private static final String BEFORE_ATTRIBUTE = ActivityEntityChanges.class.getName() + ".before";
    private static final int MAX_CHANGED_FIELDS = 50;

    private final ActivityEntityProjection projections;

    public ActivityEntityChanges(ActivityEntityProjection projections) {
        this.projections = projections;
    }

    /** Состояние сущности, к которой обращён запрос, — до того, как контроллер её изменит. */
    public void captureBefore(HttpServletRequest request, String pattern) {
        if (pattern == null) {
            return;
        }
        Map<String, String> variables = UserActivityHttpInterceptor.uriVariables(request);
        String entityType = UserActivityRoutes.entityType(pattern);
        if (!projections.tracked(entityType)) {
            return;
        }
        Map<String, Object> before = readQuietly(entityType, UserActivityRoutes.entityId(pattern, variables),
                uuid(UserActivityRoutes.projectId(variables)));
        if (before != null) {
            request.setAttribute(BEFORE_ATTRIBUTE, before);
        }
    }

    /** Есть ли у типа сущности проекция; для прочих запрос ничего не читает. */
    public boolean tracked(String entityType) {
        return projections.tracked(entityType);
    }

    /** Проект сущности, снятый до запроса: после удаления сущности взять его больше неоткуда. */
    public UUID projectId(HttpServletRequest request) {
        Map<String, Object> before = before(request);
        return before != null && before.get("project_id") instanceof UUID projectId ? projectId : null;
    }

    /** Профиль запуска сохраняется по имени: состояние до ищется по имени из тела запроса. */
    public void captureLaunchProfileBefore(HttpServletRequest request, UUID projectId, String name) {
        if (projectId == null || name == null || name.isBlank()) {
            return;
        }
        Map<String, Object> before = readQuietly("launch_profile", projections.launchProfileId(projectId, name.trim()), projectId);
        if (before != null) {
            request.setAttribute(BEFORE_ATTRIBUTE, before);
        }
    }

    /**
     * Детали изменения для события; null — менять было нечего или нечего показать.
     *
     * @param changed произошла ли операция: после отказа (4xx, 5xx) состояние не перечитывается
     */
    public Map<String, Object> details(HttpServletRequest request, String method, String entityType, String entityId,
                                       UUID projectId, boolean changed) {
        if (!changed || !projections.tracked(entityType)) {
            return null;
        }
        Map<String, Object> before = before(request);
        Map<String, Object> after = readQuietly(entityType, entityId, projectId);
        if (after == null) {
            if ("DELETE".equalsIgnoreCase(method) && before != null) {
                return mapOf("deleted", true, "before", before);
            }
            return null;
        }
        if (before == null) {
            return mapOf("created", after);
        }
        Map<String, Object> changes = diff(before, after);
        return changes.isEmpty() ? null : mapOf("changes", changes);
    }

    /** Разница по полям: вложенные объекты раскрываются через точку, списки сравниваются целиком. */
    static Map<String, Object> diff(Map<String, Object> before, Map<String, Object> after) {
        Map<String, Object> changes = new LinkedHashMap<>();
        Set<String> fields = new LinkedHashSet<>(before.keySet());
        fields.addAll(after.keySet());
        for (String field : fields) {
            diffField(changes, field, before.get(field), after.get(field));
        }
        return changes;
    }

    private static void diffField(Map<String, Object> changes, String field, Object oldValue, Object newValue) {
        if (oldValue instanceof Map<?, ?> oldMap && newValue instanceof Map<?, ?> newMap) {
            Set<String> keys = new LinkedHashSet<>();
            oldMap.keySet().forEach(key -> keys.add(String.valueOf(key)));
            newMap.keySet().forEach(key -> keys.add(String.valueOf(key)));
            for (String key : keys) {
                diffField(changes, field + "." + key, oldMap.get(key), newMap.get(key));
            }
            return;
        }
        if (Objects.equals(oldValue, newValue)) {
            return;
        }
        if (changes.size() >= MAX_CHANGED_FIELDS) {
            changes.put("_truncated", true);
            return;
        }
        changes.put(field, mapOf("old", oldValue, "new", newValue));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> before(HttpServletRequest request) {
        return request.getAttribute(BEFORE_ATTRIBUTE) instanceof Map<?, ?> before
                ? (Map<String, Object>) before : null;
    }

    private Map<String, Object> readQuietly(String entityType, String entityId, UUID projectId) {
        try {
            return projections.read(entityType, uuid(entityId), projectId).orElse(null);
        } catch (RuntimeException lookupFailure) {
            log.debug("user_activity_entity_state_unavailable type={} id={}", entityType, entityId, lookupFailure);
            return null;
        }
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    private static Map<String, Object> mapOf(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
