package ru.hgd.sdlc.application.repochat.service;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Идущий ход агента, отвязанный от HTTP-соединения. События копятся в буфере; подписчик сначала
 * получает уже накопленные события, затем — новые. Отключение подписчика снимает только его
 * подписку: ход агента продолжается, к нему можно подключиться снова.
 *
 * <p>{@link #publish} только кладёт событие в очереди подписчиков и не пишет в сеть: запись
 * клиенту идёт в потоке самого подписчика ({@link Subscription#await}). Медленный или зависший
 * клиент поэтому не задерживает ни поток агента, ни других подписчиков.
 */
public final class RepoChatLiveTurn {
    private final List<RepoChatTurnEvent> events = new ArrayList<>();
    private final List<Subscription> subscriptions = new ArrayList<>();
    private StringBuilder pendingText;
    private boolean finished;
    private volatile boolean cancelRequested;

    /** Подписывает получателя: повтор накопленных событий, затем живые. */
    public synchronized Subscription subscribe(RepoChatTurnSink sink) {
        Subscription subscription = new Subscription(sink, events);
        if (pendingText != null) {
            subscription.offer(RepoChatTurnEvent.message(pendingText.toString()));
        }
        if (!finished) {
            subscriptions.add(subscription);
        }
        return subscription;
    }

    public synchronized void publish(RepoChatTurnEvent event) {
        if (finished) {
            return;
        }
        buffer(event);
        subscriptions.removeIf(subscription -> !subscription.offer(event));
        if (event.terminal()) {
            finished = true;
            subscriptions.clear();
        }
    }

    /**
     * Кладёт событие в буфер повтора. Подряд идущие куски текста склеиваются: агент шлёт ответ
     * мелкими чанками, и без склейки буфер и повтор при attach росли бы на каждый чанк. Живые
     * подписчики при этом получают чанки как есть.
     */
    private void buffer(RepoChatTurnEvent event) {
        if ("message".equals(event.type())) {
            if (pendingText == null) {
                pendingText = new StringBuilder();
            }
            if (event.text() != null) {
                pendingText.append(event.text());
            }
            return;
        }
        if (pendingText != null) {
            events.add(RepoChatTurnEvent.message(pendingText.toString()));
            pendingText = null;
        }
        events.add(event);
    }

    public synchronized boolean finished() {
        return finished;
    }

    /** Пользователь остановил ход: его завершение — не ошибка агента. */
    public void requestCancel() {
        cancelRequested = true;
    }

    public boolean cancelRequested() {
        return cancelRequested;
    }

    synchronized int subscriberCount() {
        return subscriptions.size();
    }

    /**
     * Подписка одного клиента: закрывается по терминальному событию, при ошибке записи или явно.
     * События доставляются в потоке, вызывающем {@link #await}; у подписки один такой поток.
     */
    public static final class Subscription {
        private final RepoChatTurnSink sink;
        private final BlockingQueue<RepoChatTurnEvent> queue;
        private volatile boolean closed;
        private volatile boolean failed;

        private Subscription(RepoChatTurnSink sink, List<RepoChatTurnEvent> replay) {
            this.sink = sink;
            this.queue = new LinkedBlockingQueue<>(replay);
        }

        private boolean offer(RepoChatTurnEvent event) {
            if (closed) {
                return false;
            }
            queue.add(event);
            return true;
        }

        /**
         * Доставляет накопленные и новые события получателю, пока не кончится ход, не отключится
         * клиент или не истечёт таймаут.
         *
         * @return {@code true} — подписка закрыта (ход завершён или клиент ушёл); {@code false} —
         *         истёк таймаут, ход ещё идёт
         */
        public boolean await(Duration timeout) throws InterruptedException {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!closed) {
                long remaining = deadline - System.nanoTime();
                RepoChatTurnEvent event = remaining > 0 ? queue.poll(remaining, TimeUnit.NANOSECONDS) : queue.poll();
                if (event == null) {
                    return false;
                }
                try {
                    sink.send(event);
                } catch (IOException | RuntimeException ex) {
                    failed = true;
                    close();
                    return true;
                }
                if (event.terminal()) {
                    close();
                }
            }
            return true;
        }

        /** Снимает подписку: новые события ей больше не копятся. */
        public void close() {
            closed = true;
            queue.clear();
        }

        public boolean clientGone() {
            return failed;
        }
    }
}
