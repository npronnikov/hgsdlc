package ru.hgd.sdlc.adapters.rest.repochat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import ru.hgd.sdlc.application.repochat.service.RepoChatTurnEvent;
import ru.hgd.sdlc.application.repochat.service.RepoChatTurnSink;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * NDJSON-строки событий хода и {@code ping} поверх {@link ResponseBodyEmitter}. Пишет только
 * поток стрима ({@link RepoChatStreamPump}); ping отправляется им же в паузах между событиями
 * и держит соединение живым на долгих инструментах.
 */
final class RepoChatNdjsonSink implements RepoChatTurnSink {
    static final long PING_INTERVAL_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(15);

    private final ResponseBodyEmitter emitter;
    private final ObjectMapper objectMapper;
    private volatile boolean broken;
    private long lastWriteNanos = System.nanoTime();

    RepoChatNdjsonSink(ResponseBodyEmitter emitter, ObjectMapper objectMapper) {
        this.emitter = emitter;
        this.objectMapper = objectMapper;
    }

    /** Клиент отключился, соединение истекло или запись не удалась. */
    boolean broken() {
        return broken;
    }

    void markBroken() {
        broken = true;
    }

    void ping() throws IOException {
        write(Map.of("type", "ping"));
    }

    /** ping, если с последней записи прошло не меньше интервала. */
    void pingIfIdle() throws IOException {
        if (System.nanoTime() - lastWriteNanos >= PING_INTERVAL_NANOS) {
            ping();
        }
    }

    @Override
    public void send(RepoChatTurnEvent event) throws IOException {
        write(toMap(event));
    }

    static Map<String, Object> toMap(RepoChatTurnEvent event) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("type", event.type());
        putIfPresent(line, "text", event.text());
        putIfPresent(line, "id", event.id());
        putIfPresent(line, "title", event.title());
        putIfPresent(line, "kind", event.kind());
        putIfPresent(line, "status", event.status());
        putIfPresent(line, "stop_reason", event.stopReason());
        putIfPresent(line, "code", event.code());
        putIfPresent(line, "message", event.message());
        if ("question".equals(event.type()) || "question_answered".equals(event.type())) {
            line.put("question_id", event.id());
        }
        if (event.questions() != null) {
            line.put("questions", event.questions().stream().map(question -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("header", question.header());
                item.put("question", question.question());
                item.put("multi_select", question.multiSelect());
                item.put("options", question.options().stream().map(option -> {
                    Map<String, Object> value = new LinkedHashMap<>();
                    value.put("label", option.label());
                    value.put("description", option.description());
                    return value;
                }).toList());
                return item;
            }).toList());
        }
        return line;
    }

    private static void putIfPresent(Map<String, Object> line, String key, String value) {
        if (value != null) {
            line.put(key, value);
        }
    }

    private void write(Map<String, ?> event) throws IOException {
        if (broken) {
            throw new IOException("repo chat stream is closed");
        }
        // байты, а не строка: StringHttpMessageConverter без charset в типе писал бы ISO-8859-1
        byte[] line = (objectMapper.writeValueAsString(event) + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            emitter.send(line, MediaType.APPLICATION_NDJSON);
            lastWriteNanos = System.nanoTime();
        } catch (IOException | IllegalStateException ex) {
            broken = true;
            throw ex instanceof IOException io ? io : new IOException(ex.getMessage(), ex);
        }
    }
}
