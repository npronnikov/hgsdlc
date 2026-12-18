package ru.hgd.sdlc.application.externalgate.port.out;

/**
 * Хранилище секретов адаптеров. В БД попадает только шифротекст AES-GCM;
 * открытое значение никогда не возвращается через API.
 */
public interface SecretStorePort {

    /** Сохраняет значение, возвращает opaque-ссылку вида encdb://&lt;uuid&gt;. */
    String store(byte[] value);

    byte[] resolve(String reference);

    void delete(String reference);
}
