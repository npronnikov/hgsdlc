package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Исходящий вызов в другую систему — событие журнала: куда, чем кончилось и к какому запуску
 * относится. Записываются вебхуки, отправка задания во внешний шлюз и создание merge request
 * в хранилище исходников. Адрес и заголовки не переносятся — только имя системы: в адресе
 * и заголовках бывают токены. Запись никогда не мешает самому вызову.
 */
@Service
public class IntegrationCallRecorder {

    private static final Logger log = LoggerFactory.getLogger(IntegrationCallRecorder.class);
    private static final String SYSTEM_ACTOR = "system";
    private static final Pattern SERVER_ERROR_STATUS = Pattern.compile("http_5\\d\\d");
    private static final String TRANSPORT_ERROR = "transport_error";
    private static final String DELIVERY_UNKNOWN = "delivery_unknown";

    private final UserActivityRecorder recorder;
    /** Доступность компонентов: необязательная зависимость — вызов не должен зависеть от того, кто за ним следит. */
    @Autowired(required = false)
    private ComponentAvailabilityTracker availability;

    public IntegrationCallRecorder(UserActivityRecorder recorder) {
        this.recorder = recorder;
    }

    /**
     * @param system       какая система вызывалась: {@code webhook}, {@code external_gate}, {@code scm}
     * @param destination  её имя — вебхук, адаптер или провайдер
     * @param runId        запуск, ради которого сделан вызов; может быть пустым
     * @param success      принят ли вызов
     * @param status       код состояния ответа или транспортный код: {@code http_502}, {@code transport_error}
     * @param errorMessage полный текст ошибки: фабрика события маскирует его и лишь затем усекает до колонки
     */
    public void call(String system, String destination, UUID runId, UUID projectId,
                     boolean success, String status, String errorMessage) {
        call(system, destination, runId, projectId, success, status, errorMessage, Map.of());
    }

    /** {@code facts} — сведения о вызове сверх адресата и кода: вид провайдера, наблюдённое состояние. */
    public void call(String system, String destination, UUID runId, UUID projectId,
                     boolean success, String status, String errorMessage, Map<String, Object> facts) {
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("destination_system", destination);
            if (status != null) {
                details.put("status", status);
            }
            details.putAll(facts);
            recorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.INTEGRATION_CALL)
                    .action("integration." + system)
                    .userId(SYSTEM_ACTOR)
                    .displayName(SYSTEM_ACTOR)
                    .onBehalfOf(SYSTEM_ACTOR)
                    .entityType(runId == null ? "integration_target" : "run")
                    .entityId(runId == null ? destination : runId.toString())
                    .entityTitle(runId == null ? null : destination)
                    .projectId(projectId)
                    .result(success ? ActivityResult.SUCCESS : ActivityResult.FAILURE)
                    .errorCode(success ? null : status)
                    .errorMessage(success ? null : text(errorMessage))
                    .details(details)
                    .build());
        } catch (RuntimeException auditFailure) {
            log.warn("user_activity_integration_call_record_failed system={} destination={}", system, destination, auditFailure);
        }
        trackAvailability(system, destination, projectId, success, status, errorMessage);
    }

    /**
     * Класс недоступности: транспорт не донёс вызов, доставка неизвестна или система ответила 5xx.
     * Отклонение (4xx, ошибка данных) — ответ компонента, то есть доступность.
     */
    static boolean unavailabilityClass(String status) {
        return TRANSPORT_ERROR.equals(status) || DELIVERY_UNKNOWN.equals(status)
                || status != null && SERVER_ERROR_STATUS.matcher(status).matches();
    }

    private void trackAvailability(String system, String destination, UUID projectId, boolean success,
                                   String status, String errorMessage) {
        ComponentAvailabilityTracker.ComponentKind kind = ComponentAvailabilityTracker.ComponentKind.ofIntegrationSystem(system);
        if (kind == null || availability == null) {
            return;
        }
        try {
            if (success || !unavailabilityClass(status)) {
                availability.succeeded(kind, destination, projectId);
            } else {
                availability.failed(kind, destination, projectId, status, text(errorMessage));
            }
        } catch (RuntimeException trackingFailure) {
            log.warn("user_activity_component_tracking_failed system={} destination={}", system, destination, trackingFailure);
        }
    }

    /**
     * Текст ошибки без усечения. Усечение до колонки раньше маскировки оставляло обрывок секрета,
     * пересёкшего границу, — шаблоны маскировки его уже не узнают.
     */
    private static String text(String message) {
        return message == null || message.isBlank() ? null : message.strip();
    }
}
