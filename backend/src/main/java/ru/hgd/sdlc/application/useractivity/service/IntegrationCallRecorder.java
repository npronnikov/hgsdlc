package ru.hgd.sdlc.application.useractivity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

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
    private static final int MAX_MESSAGE = 500;

    private final UserActivityRecorder recorder;

    public IntegrationCallRecorder(UserActivityRecorder recorder) {
        this.recorder = recorder;
    }

    /**
     * @param system       какая система вызывалась: {@code webhook}, {@code external_gate}, {@code scm}
     * @param destination  её имя — вебхук, адаптер или провайдер
     * @param runId        запуск, ради которого сделан вызов; может быть пустым
     * @param success      принят ли вызов
     * @param status       код состояния ответа или транспортный код: {@code http_502}, {@code transport_error}
     * @param errorMessage текст ошибки после усечения
     */
    public void call(String system, String destination, UUID runId, UUID projectId,
                     boolean success, String status, String errorMessage) {
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("destination_system", destination);
            if (status != null) {
                details.put("status", status);
            }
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
                    .errorMessage(success ? null : cut(errorMessage))
                    .details(details)
                    .build());
        } catch (RuntimeException auditFailure) {
            log.warn("user_activity_integration_call_record_failed system={} destination={}", system, destination, auditFailure);
        }
    }

    private static String cut(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        String trimmed = message.strip();
        return trimmed.length() <= MAX_MESSAGE ? trimmed : trimmed.substring(0, MAX_MESSAGE);
    }
}
