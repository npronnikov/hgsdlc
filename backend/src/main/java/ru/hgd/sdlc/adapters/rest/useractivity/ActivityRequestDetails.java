package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Подробности действия, которые известны только коду запроса: вердикт и комментарий решения,
 * причина отклонения. Перехватчик журнал не читает тела запросов — контроллер оставляет
 * готовые значения в атрибуте запроса, и они попадают в детали события после маскировки.
 */
public final class ActivityRequestDetails {

    private static final String ATTRIBUTE = ActivityRequestDetails.class.getName() + ".details";

    private ActivityRequestDetails() {
    }

    /** Добавляет подробности к событию, которое перехватчик запишет по этому запросу. */
    public static void add(HttpServletRequest request, Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return;
        }
        Map<String, Object> collected = snapshot(request);
        collected.putAll(details);
        request.setAttribute(ATTRIBUTE, collected);
    }

    /** То же для кода, у которого нет объекта запроса: берёт запрос текущего потока. */
    public static void addCurrent(Map<String, Object> details) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servlet) {
            add(servlet.getRequest(), details);
        }
    }

    /** Карта деталей по парам «ключ, значение»; пустые значения и значения-заглушки пропускаются. */
    public static Map<String, Object> details(Object... keyValues) {
        Map<String, Object> details = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            if (value != null) {
                details.put(String.valueOf(keyValues[i]), value);
            }
        }
        return details;
    }

    /** Копия подробностей запроса; пустая, если контроллер ничего не оставлял. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> snapshot(HttpServletRequest request) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (request.getAttribute(ATTRIBUTE) instanceof Map<?, ?> details) {
            for (Map.Entry<?, ?> entry : details.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
        }
        return copy;
    }

    static void merge(HttpServletRequest request, Map<String, Object> target) {
        target.putAll(snapshot(request));
    }
}
