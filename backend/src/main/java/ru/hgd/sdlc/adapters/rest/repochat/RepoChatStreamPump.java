package ru.hgd.sdlc.adapters.rest.repochat;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import ru.hgd.sdlc.application.execution.exception.CapacityUnavailableException;
import ru.hgd.sdlc.application.repochat.service.RepoChatLiveTurn;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Доставка событий хода клиентам. Стрим держит поток, пока идёт ход, поэтому стримы живут
 * на своём пуле, а не на общем MVC/runtime executor: открытые вкладки чатов не отнимают
 * потоки у выполнения flow и стримов ассистента. Число одновременных стримов ограничено;
 * сверх лимита — 503 до старта хода.
 */
@Slf4j
@Component
class RepoChatStreamPump {
    static final int MAX_STREAMS = 64;
    private static final Duration AWAIT_SLICE = Duration.ofSeconds(5);

    private final ObjectMapper objectMapper;
    private final Semaphore slots = new Semaphore(MAX_STREAMS);
    private final ExecutorService executor = Executors.newCachedThreadPool(new StreamThreadFactory());

    RepoChatStreamPump(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Резервирует место под стрим, затем получает ход (для нового сообщения — запускает его) и
     * подписывает на него NDJSON-ответ. Ошибка {@code turnSource} отдаётся вызывающему как есть,
     * место освобождается.
     */
    ResponseBodyEmitter stream(Supplier<RepoChatLiveTurn> turnSource) {
        if (!slots.tryAcquire()) {
            throw new CapacityUnavailableException("Too many open repo chat streams",
                    Map.of("max_streams", MAX_STREAMS));
        }
        boolean handedOff = false;
        try {
            RepoChatLiveTurn turn = turnSource.get();
            ResponseBodyEmitter emitter = new ResponseBodyEmitter();
            RepoChatNdjsonSink sink = new RepoChatNdjsonSink(emitter, objectMapper);
            // клиент ушёл, истёк async-таймаут или ответ уже закрыт: поток стрима выйдет на ближайшей проверке
            emitter.onCompletion(sink::markBroken);
            emitter.onTimeout(sink::markBroken);
            emitter.onError(ex -> sink.markBroken());
            // Первая строка — из потока запроса: emitter буферизует её и сбрасывает в initialize()
            // тем же потоком, и ответ коммитится до выхода из фильтров. Иначе HeaderWriterFilter
            // Spring Security дописывал бы заголовки на выходе из цепочки параллельно с записью
            // потока стрима (ответ сервлета не потокобезопасен).
            try {
                sink.ping();
            } catch (IOException ex) {
                throw new java.io.UncheckedIOException(ex);
            }
            executor.execute(() -> {
                try {
                    pump(turn, sink, emitter);
                } finally {
                    slots.release();
                }
            });
            handedOff = true;
            return emitter;
        } finally {
            if (!handedOff) {
                slots.release();
            }
        }
    }

    private static void pump(RepoChatLiveTurn turn, RepoChatNdjsonSink sink, ResponseBodyEmitter emitter) {
        RepoChatLiveTurn.Subscription subscription = turn.subscribe(sink);
        try {
            // отключение клиента снимает только эту подписку: сам ход продолжается
            while (!subscription.await(AWAIT_SLICE)) {
                if (subscription.clientGone() || sink.broken()) {
                    break;
                }
                sink.pingIfIdle();
            }
        } catch (IOException ex) {
            log.debug("repo chat stream ping failed: {}", ex.toString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } finally {
            subscription.close();
            completeQuietly(emitter);
        }
    }

    private static void completeQuietly(ResponseBodyEmitter emitter) {
        try {
            emitter.complete();
        } catch (RuntimeException ex) {
            log.debug("repo chat stream complete failed: {}", ex.toString());
        }
    }

    private static final class StreamThreadFactory implements java.util.concurrent.ThreadFactory {
        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "repo-chat-stream-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
