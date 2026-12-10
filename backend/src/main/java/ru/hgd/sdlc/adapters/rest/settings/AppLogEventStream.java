package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.rest.SseStreamHub;
import ru.hgd.sdlc.application.applogs.config.AppLogsProperties;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.function.BooleanSupplier;

@Slf4j
@Component
@RequiredArgsConstructor
public class AppLogEventStream {
    private final SseStreamHub sse = SseStreamHub.named("app-logs");
    private final AppLogTailService tails;
    private final AppLogsProperties properties;
    private final ObjectMapper objectMapper;

    public ResponseEntity<SseEmitter> open(Identity worker, BooleanSupplier current) {
        SseEmitter emitter = new SseEmitter(0L);
        tails.activeLogFile().ifPresentOrElse(file -> openTail(emitter, file, worker, current), () -> {
            try {
                emitter.send(SseEmitter.event().name("disabled").data(json(frame(worker, null, Map.of()))));
                emitter.complete();
            } catch (IOException | IllegalStateException ignored) {
                // Client disconnected before the response could be sent.
            }
        });
        return response(emitter);
    }

    static ResponseEntity<SseEmitter> response(SseEmitter emitter) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    private void openTail(SseEmitter emitter, Path file, Identity worker, BooleanSupplier current) {
        var connection = sse.open(emitter);
        var state = new TailState();
        sse.execute(() -> {
            if (stillCurrent(connection, worker, current)) {
                sendSnapshot(connection, file, state, worker, current);
            }
        });
        ScheduledFuture<?> poll = sse.scheduleAtFixedRate(() -> {
            if (stillCurrent(connection, worker, current)) {
                poll(connection, file, state, worker, current);
            }
        }, properties.getPollMillis());
        connection.onCancel(() -> poll.cancel(false));
    }

    private boolean stillCurrent(SseStreamHub.Connection connection, Identity worker, BooleanSupplier current) {
        try {
            if (current.getAsBoolean()) {
                return true;
            }
        } catch (RuntimeException unavailable) {
            log.debug("Worker observability check failed", unavailable);
        }
        sse.write(connection, SseEmitter.event().name("offline").data(json(frame(worker, null, Map.of()))));
        sse.close(connection);
        connection.emitter.complete();
        return false;
    }

    private void sendSnapshot(SseStreamHub.Connection connection, Path file, TailState state,
            Identity worker, BooleanSupplier current) {
        AppLogTailService.Tail tail;
        state.fileKey = fileKey(file);
        try {
            tail = tails.readTail(file, properties.getTailBytes());
        } catch (NoSuchFileException ex) {
            tail = new AppLogTailService.Tail(false, "", 0L);
        } catch (IOException ex) {
            sse.abort(connection, ex);
            return;
        }
        state.offset = tail.endOffset();
        if (!stillCurrent(connection, worker, current)) {
            return;
        }
        send(connection, "snapshot", worker, state,
                Map.of("path", file.toString(), "truncated", tail.truncated(), "content", tail.content()));
    }

    private void poll(SseStreamHub.Connection connection, Path file, TailState state, Identity worker,
            BooleanSupplier current) {
        Object currentKey = fileKey(file);
        boolean replaced = currentKey != null && !Objects.equals(state.fileKey, currentKey);
        var tick = tails.tick(file, state.offset, state.missed || replaced);
        state.missed = tick.type() == AppLogTailService.TickType.MISS;
        if (state.missed || tick.type() == AppLogTailService.TickType.IDLE) {
            return;
        }
        if (!stillCurrent(connection, worker, current)) {
            return;
        }
        state.offset = tick.nextOffset();
        state.fileKey = currentKey;
        if (tick.type() == AppLogTailService.TickType.LOG) {
            send(connection, "log", worker, state, Map.of("content", tick.content(), "next_offset", tick.nextOffset()));
        } else {
            state.generation = UUID.randomUUID();
            send(connection, "reset", worker, state, Map.of("path", file.toString(), "truncated", tick.truncated(),
                    "content", tick.content(), "reason", "rollover"));
        }
    }

    private Object fileKey(Path file) {
        try {
            var attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return attributes.fileKey() == null ? attributes.creationTime() : attributes.fileKey();
        } catch (IOException unavailable) {
            return null;
        }
    }

    private void send(SseStreamHub.Connection connection, String event, Identity worker, TailState state,
            Map<String, ?> payload) {
        var cursor = worker == null ? null : worker.incarnationId() + ":" + state.generation + ":" + state.offset;
        var builder = SseEmitter.event().name(event).data(json(frame(worker, cursor, payload)));
        if (cursor != null) {
            builder.id(cursor);
        }
        sse.write(connection, builder);
    }

    private Map<String, ?> frame(Identity worker, String cursor, Map<String, ?> payload) {
        if (worker == null) {
            return payload;
        }
        var result = new LinkedHashMap<String, Object>(payload);
        result.put("worker_id", worker.workerId());
        result.put("incarnation_id", worker.incarnationId());
        result.put("captured_at", Instant.now());
        if (cursor != null) {
            result.put("cursor", cursor);
        }
        return result;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            // недостижимо для record из строк/примитивов
            return "{}";
        }
    }

    private static final class TailState {
        private long offset;
        private boolean missed;
        private Object fileKey;
        private UUID generation = UUID.randomUUID();
    }
}
