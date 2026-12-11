package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.util.List;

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
     * @param batchId  идентификатор пакета
     * @param checksum контрольная сумма содержимого пакета (sha256, hex)
     * @param bytes    размер пакета
     * @param records  число строк в пакете
     */
    record ArchiveResult(String batchId, String checksum, long bytes, int records) {
    }
}
