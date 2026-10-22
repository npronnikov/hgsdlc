package ru.hgd.sdlc.application.externalgate.port.out;

/**
 * Хранилище секретов адаптеров. Значение никогда не попадает в БД:
 * физическое хранилище — AES-GCM-таблица (encdb://) или in-memory для dev/тестов.
 */
public interface SecretStorePort {

    /** Сохраняет значение, возвращает opaque-ссылку вида encdb://&lt;uuid&gt;. */
    String store(byte[] value);

    byte[] resolve(String reference);

    void delete(String reference);
}
