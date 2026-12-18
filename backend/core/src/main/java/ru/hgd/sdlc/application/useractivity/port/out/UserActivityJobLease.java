package ru.hgd.sdlc.application.useractivity.port.out;

import java.time.Duration;

/**
 * Аренда фоновой работы журнала между экземплярами: в один момент одну работу ведёт один
 * экземпляр. Экземпляр, не получивший аренду, пропускает запуск молча; остановившийся экземпляр
 * освобождает её не дольше чем за срок.
 */
public interface UserActivityJobLease {

    String CLEANUP = "cleanup";
    String INTEGRITY = "integrity";

    /** Берёт аренду на срок; false — её держит другой экземпляр. */
    boolean acquire(String job, Duration lease);

    /**
     * Продлевает аренду, взятую этим экземпляром; false — срок истёк и аренду взял другой экземпляр,
     * работу надо остановить.
     */
    boolean renew(String job, Duration lease);

    /** Отдаёт аренду: следующий экземпляр не ждёт истечения срока. */
    void release(String job);
}
