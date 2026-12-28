package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.util.List;
import java.util.Optional;

/**
 * Архив строк журнала перед удалением. Пакет получает идентификатор и контрольную сумму —
 * они попадают в событие архивации, поэтому архив можно найти и сверить по записи журнала.
 * Адаптер по умолчанию пишет пакет файлом в формате контракта событий; его можно заменить
 * на внешний носитель, не трогая очистку.
 */
public interface UserActivityArchivePort {

    /**
     * Складывает строки в архив. Исключение означает, что архив не принял пакет: очистка
     * в этом случае не выполняется.
     */
    ArchiveResult archive(List<UserActivityEventEntity> events);

    /**
     * Почему архив не сможет принять пакет; пусто — заданный архив готов писать. Проверяется записью
     * и удалением пробного файла в каталоге: каталог, который есть, но не принимает запись, копией
     * не является, и политика журнала не должна называть его архивом.
     */
    default Optional<String> unavailabilityReason() {
        return Optional.empty();
    }

    /** null — причина не читается (ручная сборка); иначе причина, почему архив не готов, либо пусто. */
    static Optional<String> unavailable(UserActivityArchivePort archive) {
        if (archive == null) {
            return Optional.of("not_configured");
        }
        try {
            Optional<String> reason = archive.unavailabilityReason();
            return reason == null ? Optional.empty() : reason;
        } catch (RuntimeException notAnswering) {
            return Optional.of("unavailable");
        }
    }

    /**
     * @param batchId  идентификатор пакета
     * @param checksum SHA-256 содержимого пакета — 64 шестнадцатеричных знака
     * @param bytes    размер пакета
     * @param records  число строк в пакете
     */
    record ArchiveResult(String batchId, String checksum, long bytes, int records) {
    }
}
