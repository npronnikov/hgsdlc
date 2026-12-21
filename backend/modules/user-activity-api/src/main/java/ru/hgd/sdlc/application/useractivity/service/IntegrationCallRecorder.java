package ru.hgd.sdlc.application.useractivity.service;

import java.util.Map;
import java.util.UUID;

/**
 * Исходящий вызов в другую систему — событие журнала: куда, чем кончилось и к какому запуску относится.
 * Адрес и заголовки не переносятся — только имя системы: в адресе и заголовках бывают токены.
 * Запись никогда не мешает самому вызову.
 */
public interface IntegrationCallRecorder {

    /**
     * @param system       какая система вызывалась: {@code webhook}, {@code external_gate}, {@code scm}
     * @param destination  её имя — вебхук, адаптер или провайдер
     * @param runId        запуск, ради которого сделан вызов; может быть пустым
     * @param success      принят ли вызов
     * @param status       код состояния ответа или транспортный код: {@code http_502}, {@code transport_error}
     * @param errorMessage полный текст ошибки: фабрика события маскирует его и лишь затем усекает до колонки
     */
    void call(String system, String destination, UUID runId, UUID projectId,
              boolean success, String status, String errorMessage);

    /** {@code facts} — сведения о вызове сверх адресата и кода: вид провайдера, наблюдённое состояние. */
    void call(String system, String destination, UUID runId, UUID projectId,
              boolean success, String status, String errorMessage, Map<String, Object> facts);
}
