package ru.hgd.sdlc.useractivity;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Хранилище журнала, которое тест велит отказывать. Его вызывает нить писателя — в том числе между
 * запросами теста и после его конца, — поэтому команда меняется потокобезопасно: атомарной
 * ссылкой на условие отказа. Подмена методов шпиона Mockito из нити теста ломала параллельный
 * вызов писателя («AssertionError» внутри заглушки), и событие теряло уведомление о недоступности.
 * Подключается {@link Configuration} в тестах, которым нужен отказ хранилища.
 */
@RequiredArgsConstructor
public class FaultyJournalStore implements UserActivityEventSink {

    private final JdbcUserActivityStore delegate;
    private final AtomicReference<Predicate<List<UserActivityEvent>>> rejection = new AtomicReference<>();

    /** Каждая запись оканчивается отказом «хранилище не отвечает». */
    public void rejectEverything() {
        rejection.set(events -> true);
    }

    /** Отказывает только батчу, в котором есть событие с таким действием; остальные пишет как обычно. */
    public void rejectBatchesContaining(String action) {
        rejection.set(events -> events.stream().anyMatch(event -> action.equals(event.action())));
    }

    public void acceptEverything() {
        rejection.set(null);
    }

    @Override
    public void append(List<UserActivityEvent> events) {
        Predicate<List<UserActivityEvent>> when = rejection.get();
        if (when != null && when.test(events)) {
            throw new DataAccessResourceFailureException("journal store is down");
        }
        delegate.append(events);
    }

    /** Впереди настоящего хранилища: писатель и читатель топика пишут через подмену. */
    @TestConfiguration
    public static class Configuration {

        @Bean
        @Primary
        public FaultyJournalStore faultyJournalStore(JdbcUserActivityStore realStore) {
            return new FaultyJournalStore(realStore);
        }
    }
}
