package ru.hgd.sdlc.adapters.rest.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Исход потокового ответа, который журнал читает из атрибута запроса. Поток всегда отвечает 200,
 * и об исходе хода говорит только терминальная строка NDJSON: код и текст ошибки, полученные
 * клиентом, остаются в запросе, а перехватчик переносит их в событие. Строку оставляет тот, кто
 * кладёт поток в ответ: контроллер — у строк, которые пишет сам, и выход потока
 * ({@link TrackedOutput}) — у строк исполнителя хода: ход выполняется на worker и в общем случае
 * доходит до контроллера через внутренний HTTP-поток, так что исход узнаётся из терминальной
 * строки, а не из возврата исполнителя.
 */
public final class ActivityStreamOutcome {

    /** Код и текст ошибки, ушедшие клиенту в теле потока. */
    public record Error(String code, String message) {
    }

    private static final String ATTRIBUTE = ActivityStreamOutcome.class.getName() + ".error";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ActivityStreamOutcome() {
    }

    /** Поток закончился ошибкой; код null — ход прошёл, записи нет. */
    public static void failed(HttpServletRequest request, String code, String message) {
        if (request != null && code != null) {
            request.setAttribute(ATTRIBUTE, new Error(code, message));
        }
    }

    /** Исход хода, оставленный в запросе; null — ход не ошибся. Перехватчик журнала живёт в модуле реализации. */
    public static Error failure(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof Error error ? error : null;
    }

    /**
     * Выход потока, запоминающий свою последнюю строку. При закрытии терминальная строка
     * прочитывается: если ход закончился ошибкой, её код и текст остаются в запросе журнала.
     * Сам ответ не закрывается — его закрывает контейнер.
     */
    public static final class TrackedOutput extends OutputStream {
        private final OutputStream out;
        private final HttpServletRequest request;
        /** Недописанная строка и последняя завершённая: терминальная строка потока заканчивается переводом строки. */
        private ByteArrayOutputStream line = new ByteArrayOutputStream();
        private ByteArrayOutputStream lastLine = new ByteArrayOutputStream();

        public TrackedOutput(OutputStream out, HttpServletRequest request) {
            this.out = out;
            this.request = request;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            if (b == '\n') {
                endOfLine();
            } else {
                line.write(b);
            }
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            out.write(buffer, offset, length);
            int lastNewline = -1;
            for (int index = offset + length - 1; index >= offset; index--) {
                if (buffer[index] == '\n') {
                    lastNewline = index;
                    break;
                }
            }
            if (lastNewline >= offset) {
                line.write(buffer, offset, lastNewline - offset);
                endOfLine();
                line.write(buffer, lastNewline + 1, offset + length - lastNewline - 1);
            } else {
                // без перевода строки неполная строка начинается с offset, а не с начала буфера
                line.write(buffer, offset, length);
            }
        }

        @Override
        public void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            try {
                out.flush();
            } finally {
                terminalLine();
            }
        }

        private void endOfLine() {
            lastLine = line;
            line = new ByteArrayOutputStream();
        }

        private void terminalLine() {
            ByteArrayOutputStream terminal = line.size() > 0 ? line : lastLine;
            String text = terminal.toString(StandardCharsets.UTF_8).strip();
            if (request == null || text.isEmpty()) {
                return;
            }
            try {
                JsonNode event = MAPPER.readTree(text);
                if ("error".equals(event.path("type").asText())) {
                    failed(request, event.path("code").asText(null), event.path("message").asText(null));
                }
            } catch (IOException ignored) {
                // поток оборван посреди строки: исход хода остаётся неизвестным, записи нет
            }
        }
    }
}
