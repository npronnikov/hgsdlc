package ru.hgd.sdlc.leakrepro;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.http.sse.SseStreamHub;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantProposalController;
import ru.hgd.sdlc.application.assistant.model.AssistantEventType;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Репро + фикс (wf_68069663 #7): единственный SSE-writer поток, блокирующий send
 * без таймаута, unbounded queue — и watchdog, который это чинит.
 *
 * <p>РЕПРО (премиса лика, воспроизводится до дедлайна): {@code SSE_WRITER} —
 * приватный статический single-thread scheduled executor, единственный поток,
 * которому разрешено писать в SSE-сокеты; каждый подписчик eventBus лишь ставит в
 * него задачу {@code SSE_WRITER.execute(() -> write(...))}, а {@code write()} делает
 * блокирующий {@code SseEmitter.send} без send-таймаута (эмиттер создан как
 * {@code new SseEmitter(0L)}). Один «зависший» клиент (TCP zero window: соединение
 * ACKается, но не читается) паркует единственный writer-поток навсегда; каждое
 * последующее событие ЛЮБОГО пользователя лишь копится в неограниченной очереди
 * задачи, удерживающей эмиттер + payload; SSE-стриминг мёртв для всех.
 *
 * <p>ФИКС (проверяется этим тестом): per-connection дедлайн на один send
 * ({@code sendStallTimeoutMillis}, по умолчанию 30 с, здесь инъектится 200 мс) +
 * watchdog на СВОЁМ демоне — не на SSE_WRITER, потому что тот сам паркуется.
 * Watchdog снимает подписчика с eventBus, отменяет heartbeat, а затем force-complete'ит
 * эмиттер из одноразового демона-потока: в сервлет-контейнере завершение async-запроса
 * закрывает response, заблокированный write падает IOException'ом, единственный
 * writer-поток освобождается и вырабатывает очередь.
 *
 * <p>Сценарий: alice и bob подписаны реальным путём контроллера ({@code events()});
 * carol — «зависший» клиент: её подписка регистрируется тем же внутренним путём
 * ({@code openStream}), но эмиттер — Mockito-мок, чей {@code send()} ждёт CountDownLatch
 * (эквивалент zero-window-сокета), а заглушка {@code completeWithError(...)} отпускает
 * latch (эквивалент контейнера, закрывающего response по force-complete — после этого
 * write «падает» IOException'ом, как в настоящем контейнере).
 *
 * <p>Пиннинги фикса: (1) после инъектированного дедлайна watchdog освобождает writer —
 * события ДРУГИХ пользователей доставляются без всякого участия зависшего клиента;
 * (2) подписчик carol снят с eventBus, её heartbeat отменён, connection удалён из
 * трекинга; (3) очередь дренирована (canary-задача после всех событий выполняется);
 * (4) publish-и остаются неблокирующими всё время (F15 сохранён); (5) события carol
 * после force-complete больше не ставятся в очередь.
 */
class AssistantSseWriterStallLeakReproTest {

    private static final int EVENTS_PER_USER = 25;
    private static final String PAYLOAD_MARKER = "\"leak7\":";
    private static final long INJECTED_STALL_DEADLINE_MILLIS = 200L;
    private static final long AWAIT_MILLIS = 5_000L;

    /** Страховка провала: latch стопорения чистится даже при упавшем assert. */
    private volatile CountDownLatch stallLatch;
    private volatile long originalStallTimeoutMillis;
    private final List<SseEmitter> ownedEmitters = new ArrayList<>();

    // Реальный контроллер с реальным eventBus (Spring не нужен); SSE-механика — в
    // именованном хабе "assistant", общем на JVM (тот же, что у Spring-контекста).
    private AssistantEventBus eventBus;
    private AssistantProposalController controller;
    private SseStreamHub hub;

    @BeforeEach
    void createControllerAndInjectShortStallDeadline() throws Exception {
        eventBus = new AssistantEventBus();
        controller = new AssistantProposalController(
                mock(AssistantProposalService.class), eventBus, new ObjectMapper());
        hub = hubOf(controller);
        originalStallTimeoutMillis = stallTimeoutField().getLong(hub);
        stallTimeoutField().setLong(hub, INJECTED_STALL_DEADLINE_MILLIS);
    }

    /**
     * Writer и watchdog хаба — static и общие на JVM: их НЕ shutdown'им (нужны другим
     * тестам). Только возвращаем дедлайн, отпускаем стопорящий send, закрываем свои
     * connection'ы (отмена heartbeat + снятие подписчика, идемпотентно) и даём очереди
     * стечь, чтобы не маскировать упавший assert cleanup-ошибкой.
     */
    @AfterEach
    void restoreAndDrainSharedWriter() throws Exception {
        stallTimeoutField().setLong(hub, originalStallTimeoutMillis);
        CountDownLatch latch = stallLatch;
        if (latch != null) {
            latch.countDown();
        }
        for (SseEmitter emitter : new ArrayList<>(ownedEmitters)) {
            closeConnectionOf(emitter);
        }
        try {
            sseWriter().submit(() -> { }).get(5, TimeUnit.SECONDS);
        } catch (Exception expectedOnBrokenState) {
            // запасной дренаж: не маскируем упавший assert cleanup-ошибкой
        }
    }

    @Test
    void watchdogForceCompletesStalledSendAndOtherUsersRecover() throws Exception {

        User alice = user("alice");
        User bob = user("bob");
        User carol = user("carol"); // будущий «зависший» клиент

        SseEmitter aliceEmitter = subscribe(controller, alice);
        SseEmitter bobEmitter = subscribe(controller, bob);
        ownedEmitters.add(aliceEmitter);
        ownedEmitters.add(bobEmitter);

        ScheduledExecutorService writer = sseWriter();

        // Служебные записи ("connected" обоих) уже выполнены, наблюдаемые счётчики чисты.
        writer.submit(() -> { }).get(5, TimeUnit.SECONDS);
        assertEquals(0, deliveredEventFrames(aliceEmitter) + deliveredEventFrames(bobEmitter),
                "до стопорения никакие полезные события не доставлялись");

        // Премиса лика не изменилась: writer-поток ровно один — и он обслуживает всех.
        long writerThreadCount = Thread.getAllStackTraces().keySet().stream()
                .filter(t -> "assistant-sse-writer".equals(t.getName())).count();
        assertEquals(1, writerThreadCount,
                "SSE_WRITER — единственный writer-поток, обслуживающий ВСЕ SSE-соединения");

        // --- carol: «зависший клиент» — подписка реальным путём, эмиттер-мок ---
        // send() без таймаута блокирует writer: zero-window клиент, ACK есть, чтения нет.
        // completeWithError(...) = force-complete watchdog'а: контейнер закрывает response,
        // заблокированный write падает IOException'ом — это моделирует заглушка.
        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch releaseStall = new CountDownLatch(1);
        stallLatch = releaseStall;
        AtomicInteger sendCount = new AtomicInteger();
        SseEmitter wedgedEmitter = mock(SseEmitter.class);
        doAnswer(invocation -> {
            sendCount.incrementAndGet();
            sendEntered.countDown();
            releaseStall.await(30, TimeUnit.SECONDS); // потолок — страховка от вечного парка
            throw new IOException("response closed by stall watchdog — write aborted");
        }).when(wedgedEmitter).send(any(SseEmitter.SseEventBuilder.class));
        doAnswer(invocation -> {
            releaseStall.countDown();
            return null;
        }).when(wedgedEmitter).completeWithError(any(Throwable.class));

        Object carolConnection = openStream(controller, wedgedEmitter, carol.getId());
        ownedEmitters.add(wedgedEmitter);
        assertTrue(sendEntered.await(5, TimeUnit.SECONDS),
                "writer-поток должен застрять внутри блокирующего send ещё до публикации событий");

        // --- событие ЛЮБОГО пользователя теперь лишь копится в неограниченной очереди ---
        long started = System.nanoTime();
        for (int i = 0; i < EVENTS_PER_USER; i++) {
            eventBus.publish(alice.getId(), event(i));
            eventBus.publish(bob.getId(), event(i));
        }
        long publishMillis = (System.nanoTime() - started) / 1_000_000L;
        assertTrue(publishMillis < 2_000,
                "publish не блокируется (подписчики только enqueue), прошло " + publishMillis + "ms");

        // Canary-задача, поставленная ПОСЛЕ всех событий: пока writer стопорен, она тоже
        // не может стартовать — очередь не двигается ни для кого.
        Future<?> canary = writer.submit(() -> { });

        // --- окно ДО дедлайна (200 мс): фикс ещё не сработал, репро-состояние наблюдаемо ---
        Thread.sleep(INJECTED_STALL_DEADLINE_MILLIS / 2);
        assertEquals(0, deliveredEventFrames(aliceEmitter) + deliveredEventFrames(bobEmitter),
                "пока send держит writer (дедлайн не истёк), ни один фрейм не доставлен");
        assertFalse(canary.isDone(), "очередь не двигается ни для кого");
        assertTrue(subscribersOf(eventBus).containsKey(carol.getId()),
                "до дедлайна подписчик зависшего клиента ещё жив — force-complete не ранний");

        // --- ФИКС: watchdog force-complete'ит зависший send, writer освобождается ---
        awaitDelivered(aliceEmitter, EVENTS_PER_USER);
        awaitDelivered(bobEmitter, EVENTS_PER_USER);

        // (3) очередь выработана до конца: canary после всех событий выполнен.
        canary.get(AWAIT_MILLIS, TimeUnit.MILLISECONDS);

        // (2) подписчик carol снят, heartbeat отменён, connection удалён из трекинга.
        Map<UUID, ?> subscribers = subscribersOf(eventBus);
        assertFalse(subscribers.containsKey(carol.getId()),
                "подписчик зависшего клиента снят с eventBus watchdog'ом");
        assertTrue(subscribers.containsKey(alice.getId()),
                "здоровые подписки не тронуты");
        assertFalse(connections().containsKey(wedgedEmitter),
                "connection зависшего клиента удалён из stall-трекинга");
        assertTrue(heartbeatCancelled(carolConnection),
                "heartbeat зависшего клиента отменён");

        // (5) события carol после force-complete больше не ставятся в очередь: её
        // подписчика нет — publish не порождает ни одного нового send по моку.
        writer.submit(() -> { }).get(AWAIT_MILLIS, TimeUnit.MILLISECONDS);
        int sendCountAfterDrain = sendCount.get();
        eventBus.publish(carol.getId(), event(999));
        writer.submit(() -> { }).get(AWAIT_MILLIS, TimeUnit.MILLISECONDS);
        assertEquals(sendCountAfterDrain, sendCount.get(),
                "после снятия подписчика publish для зависшего клиента не создаёт задач write");
    }

    private static AssistantEventBus.Event event(int i) {
        return new AssistantEventBus.Event(AssistantEventType.PROPOSAL, "{" + PAYLOAD_MARKER + i + "}");
    }

    /** Подписка реальным путём контроллера; заодно пинним осознанный выбор 0L-таймаута. */
    private static SseEmitter subscribe(AssistantProposalController controller, User user) {
        Authentication authentication = mock(Authentication.class);
        when(authentication.getPrincipal()).thenReturn(user);
        ResponseEntity<SseEmitter> response = controller.events(authentication);
        SseEmitter emitter = response.getBody();
        assertNotNull(emitter, "events() обязан вернуть эмиттер");
        // 0L (бесконечный async-таймаут) — осознанно: конечный async-таймаут — жёсткий
        // потолок на весь запрос, который успешные записи не продлевают, и он убивал бы
        // здоровые длинные стримы; зависший send теперь ограничен watchdog'ом, а не контейнером.
        assertEquals(0L, emitter.getTimeout().longValue(),
                "эмиттер создаётся с нулевым таймаутом — bounded send обеспечивает stall-watchdog");
        return emitter;
    }

    /** Ждём доставки ровно expected полезных фреймов (исправление должно уложиться в секунды). */
    private static void awaitDelivered(SseEmitter emitter, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + AWAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (deliveredEventFrames(emitter) >= expected) {
                return;
            }
            Thread.sleep(20);
        }
        assertEquals(expected, deliveredEventFrames(emitter),
                "фреймы не доставлены за " + AWAIT_MILLIS + "ms — watchdog не освободил writer");
    }

    /**
     * Число полезных фреймов, реально записанных в эмиттер (== выполненных задач
     * write(...) этого подписчика). Эмиттер без async-контекста буферизует каждый
     * send в earlySendAttempts (classpath-класс — reflection доступен); полезные
     * payload помечены {@code leak7}, чтобы не пересекаться со служебными фреймами.
     */
    private static int deliveredEventFrames(SseEmitter emitter) throws Exception {
        Field earlySends = ResponseBodyEmitter.class.getDeclaredField("earlySendAttempts");
        earlySends.setAccessible(true);
        int delivered = 0;
        // ResponseBodyEmitter.send updates earlySendAttempts under this monitor.
        synchronized (emitter) {
            for (Object element : (java.util.Set<?>) earlySends.get(emitter)) {
                Object data = ((ResponseBodyEmitter.DataWithMediaType) element).getData();
                if (data instanceof String text && text.contains(PAYLOAD_MARKER)) {
                    delivered++;
                }
            }
        }
        return delivered;
    }

    private static User user(String username) {
        return User.builder()
                .id(UUID.randomUUID())
                .username(username)
                .displayName(username)
                .passwordHash("stub")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private static SseStreamHub hubOf(AssistantProposalController controller) throws Exception {
        Field field = AssistantProposalController.class.getDeclaredField("sse");
        field.setAccessible(true);
        return (SseStreamHub) field.get(controller);
    }

    private static Field stallTimeoutField() throws Exception {
        Field field = SseStreamHub.class.getDeclaredField("sendStallTimeoutMillis");
        field.setAccessible(true);
        return field;
    }

    @SuppressWarnings("unchecked")
    private ConcurrentMap<SseEmitter, Object> connections() throws Exception {
        Field field = SseStreamHub.class.getDeclaredField("connections");
        field.setAccessible(true);
        return (ConcurrentMap<SseEmitter, Object>) field.get(hub);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> subscribersOf(AssistantEventBus eventBus) throws Exception {
        Field field = AssistantEventBus.class.getDeclaredField("subscribers");
        field.setAccessible(true);
        return (Map<UUID, Object>) field.get(eventBus);
    }

    private static Object openStream(AssistantProposalController controller, SseEmitter emitter, UUID userId)
            throws Exception {
        Method method = AssistantProposalController.class.getDeclaredMethod("openStream", SseEmitter.class, UUID.class);
        method.setAccessible(true);
        return method.invoke(controller, emitter, userId);
    }

    private void closeConnectionOf(SseEmitter emitter) throws Exception {
        Object connection = connections().get(emitter);
        if (connection != null) {
            Method method = SseStreamHub.class.getDeclaredMethod("close", connection.getClass());
            method.setAccessible(true);
            method.invoke(hub, connection);
        }
    }

    private static boolean heartbeatCancelled(Object connection) throws Exception {
        Field field = connection.getClass().getDeclaredField("heartbeat");
        field.setAccessible(true);
        ScheduledFuture<?> heartbeat = (ScheduledFuture<?>) field.get(connection);
        return heartbeat != null && heartbeat.isCancelled();
    }

    private ScheduledExecutorService sseWriter() throws Exception {
        Field field = SseStreamHub.class.getDeclaredField("writer");
        field.setAccessible(true);
        return (ScheduledExecutorService) field.get(hub);
    }
}
