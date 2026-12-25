package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.useractivity.service.ActivityDetailsSanitizer;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Подробности действия, которые известны только коду запроса: вердикт решения, факт эффекта службы.
 * Разобранное конвертером тело читает совет {@link ActivityDecisionBodyAdvice} и оставляет готовые
 * значения в атрибуте запроса; служба добавляет свои факты через контекст запроса. Перехватчик
 * соединяет их с деталями события.
 */
public final class ActivityRequestDetails {

    private ActivityRequestDetails() {
    }

    /** Добавляет подробности к событию, которое перехватчик запишет по этому запросу. */
    public static void add(HttpServletRequest request, Map<String, Object> details) {
        ServletRequestContextAdapter.addRequestDetails(request, details);
    }

    /** Копия подробностей запроса; пустая, если их никто не оставлял. */
    static Map<String, Object> snapshot(HttpServletRequest request) {
        return ServletRequestContextAdapter.requestDetails(request);
    }

    /**
     * Подробности события: снимок изменения, последним — то, что оставил код запроса (вердикт,
     * факты службы): оно точнее и одноимённые ключи заменяет.
     */
    static Map<String, Object> merged(HttpServletRequest request, Map<String, Object> details) {
        Map<String, Object> merged = new LinkedHashMap<>(details);
        merged.putAll(snapshot(request));
        return merged;
    }

    /** Идентификаторы и режимы, которые запрос назвал в теле, — без полей под именем секрета: журнал их не хранит. */
    static Map<String, Object> bodyFacts(HttpServletRequest request, ActivityDetailsSanitizer sanitizer) {
        Map<String, Object> facts = new LinkedHashMap<>(ActivityRequestFacts.of(request));
        facts.keySet().removeIf(sanitizer::isSecretKey);
        return facts;
    }

    /**
     * То же, но прежде всего — идентификаторы и режимы, которые запрос назвал в теле (их снял совет тела).
     * Только у события без снимка сущности: у создания запуска, у неотслеживаемой сущности и у отказа,
     * до службы не дошедшего, другого источника контекста нет; со снимком тело лишь повторило бы
     * запрошенные значения.
     */
    static Map<String, Object> withBodyFacts(HttpServletRequest request, Map<String, Object> details,
                                             ActivityDetailsSanitizer sanitizer) {
        Map<String, Object> merged = bodyFacts(request, sanitizer);
        merged.putAll(details);
        merged.putAll(snapshot(request));
        return merged;
    }
}
