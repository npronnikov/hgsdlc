package ru.hgd.sdlc.useractivity;

import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Событие-зонд писателя журнала: строка типа, на которую сценарии не смотрят, с известным идентификатором.
 *
 * <p>Два применения. После возвращения хранилища зонд будит писателя: тот повторяет отвергнутое через
 * экспоненциальную паузу (2, 4, 8, … секунд), но новый приход заставляет его проверить хранилище раньше — не чаще
 * минимума, и ждавшее дописывается в течение секунды. И барьер записи: писатель один и соблюдает очередь, поэтому
 * зонд появляется в таблице только после записи всего, что пришло раньше него.
 */
final class JournalProbe {

    private JournalProbe() {
    }

    /** Ставит зонд в очередь писателя и возвращает его идентификатор. */
    static UUID enqueue(UserActivityWriter writer) {
        UUID id = UUID.randomUUID();
        writer.enqueue(UserActivityEventEntity.builder()
                .id(id)
                .occurredAt(Instant.now().truncatedTo(ChronoUnit.MILLIS))
                .userId("journal-probe")
                .usernameSnapshot("journal-probe")
                .eventType(UserActivityType.AUDIT_DELIVERY_FAILED)
                .action("journal.probe")
                .result(ActivityResult.SUCCESS)
                .build());
        return id;
    }

    static boolean written(UserActivityRepository repository, UUID id) {
        return !repository.findAllById(List.of(id)).isEmpty();
    }
}
