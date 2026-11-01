package ru.hgd.sdlc.adapters.rest.settings;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.rest.SseStreamHub;
import ru.hgd.sdlc.application.applogs.config.AppLogsProperties;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.concurrent.ScheduledFuture;

/**
 * Журнал сервера: SSE follow-tail хвоста лога, для операторов платформы. Единственный эндпоинт —
 * {@code GET /stream}: первый кадр всегда отвечает, включено ли файловое логирование
 * (кадр {@code disabled}) или несёт полный снапшот хвоста.
 */
@Slf4j
@RestController
@RequestMapping("/api/app-logs")
@RequiredArgsConstructor
public class AppLogsController {

    // SSE-механика (writer, heartbeat, stall-watchdog, идемпотентный close) — в хабе;
    // writer-потоки названы "app-logs-sse-*" и не смешиваются с чужими стримами.
    private final SseStreamHub sse = SseStreamHub.named("app-logs");

    private final AppLogTailService appLogTailService;
    private final AuthorizationService authorizationService;
    private final AppLogsProperties appLogsProperties;
    private final ObjectMapper objectMapper;

    // SseEmitter не паркует поток async-воркером, в отличие от бесконечного цикла
    // в StreamingResponseBody.
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@AuthenticationPrincipal User user) {
        authorizationService.requireLogsView(user);
        // 0L (без контейнерного async-таймаута) осознанно: это жёсткий потолок ВСЕГО
        // запроса, который успешные записи не продлевают — конечное значение убивало бы
        // здоровые долгие стримы. Независимые send ограничивает stall-watchdog хаба.
        SseEmitter emitter = new SseEmitter(0L);
        // выключено → не 409, а стрим из одного кадра disabled: клиенту не нужен
        // отдельный preflight-запрос, чтобы узнать, что журнала нет
        appLogTailService.activeLogFile().ifPresentOrElse(
                file -> openStream(emitter, file),
                () -> {
                    try {
                        emitter.send(SseEmitter.event().name("disabled").data("{}"));
                        emitter.complete();
                    } catch (IOException | IllegalStateException ignored) {
                        // клиент уже ушёл — стрим закрывать нечего
                    }
                });
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    /**
     * Один живой стрим: heartbeat/watchdog/cleanup — в {@link SseStreamHub#open}; поверх —
     * первый снапшот и тики опроса. Poll-тик зарегистрирован через
     * {@link SseStreamHub.Connection#onCancel}: каждый терминальный путь хаба снимает
     * его ровно один раз.
     */
    private void openStream(SseEmitter emitter, Path file) {
        SseStreamHub.Connection connection = sse.open(emitter);
        TailState state = new TailState();
        // первый кадр — полный снапшот (ресинк буфера после реконнекта), дальше дельты
        sse.execute(() -> sendSnapshot(connection, file, state));
        ScheduledFuture<?> poll = sse.scheduleAtFixedRate(
                () -> poll(connection, file, state), appLogsProperties.getPollMillis());
        connection.onCancel(() -> poll.cancel(false));
    }

    private void sendSnapshot(SseStreamHub.Connection connection, Path file, TailState state) {
        AppLogTailService.Tail tail;
        try {
            tail = appLogTailService.readTail(file, appLogsProperties.getTailBytes());
        } catch (NoSuchFileException ex) {
            // логгер ещё не создал файл: пустой снапшот, poll дождётся появления (RESET)
            tail = new AppLogTailService.Tail(false, "", 0L);
        } catch (IOException ex) {
            log.warn("app-logs sse: tail snapshot read failed: {}", ex.toString());
            sse.abort(connection, ex);
            return;
        }
        state.offset = tail.endOffset();
        sse.write(connection, SseEmitter.event().name("snapshot")
                .data(json(new SnapshotEvent(file.toString(), tail.truncated(), tail.content()))));
    }

    /** Один тик опроса: MISS/IDLE молчат, LOG шлёт дельту, RESET — свежий хвост. */
    private void poll(SseStreamHub.Connection connection, Path file, TailState state) {
        AppLogTailService.Tick tick = appLogTailService.tick(file, state.offset, state.missed);
        state.missed = tick.type() == AppLogTailService.TickType.MISS;
        if (tick.type() == AppLogTailService.TickType.MISS || tick.type() == AppLogTailService.TickType.IDLE) {
            return;
        }
        state.offset = tick.nextOffset();
        if (tick.type() == AppLogTailService.TickType.LOG) {
            sse.write(connection, SseEmitter.event().name("log")
                    .data(json(new LogEvent(tick.content(), tick.nextOffset()))));
        } else {
            sse.write(connection, SseEmitter.event().name("reset")
                    .data(json(new ResetEvent(file.toString(), tick.truncated(),
                            tick.content(), "rollover"))));
        }
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            // недостижимо для record из строк/примитивов
            return "{}";
        }
    }

    /** Состояние follow-tail одного стрима; трогается только из app-logs-sse-writer. */
    private static final class TailState {
        private long offset;
        private boolean missed;
    }

    // ---- Response types ----

    record SnapshotEvent(
            @JsonProperty("path") String path,
            @JsonProperty("truncated") boolean truncated,
            @JsonProperty("content") String content
    ) {}

    record LogEvent(
            @JsonProperty("content") String content,
            @JsonProperty("next_offset") long nextOffset
    ) {}

    record ResetEvent(
            @JsonProperty("path") String path,
            @JsonProperty("truncated") boolean truncated,
            @JsonProperty("content") String content,
            @JsonProperty("reason") String reason
    ) {}
}
