package ru.hgd.sdlc.adapters.persistence.externalgate;

import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fallback без master key (локальная разработка и тесты): секреты живут
 * только в памяти процесса и пропадают при рестарте.
 */
public class InMemorySecretStore implements SecretStorePort {
    private static final String REF_PREFIX = "mem://";
    private final Map<String, byte[]> values = new ConcurrentHashMap<>();

    @Override
    public String store(byte[] value) {
        String ref = REF_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.util.UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        values.put(ref, value);
        return ref;
    }

    @Override
    public byte[] resolve(String reference) {
        byte[] value = values.get(reference);
        if (value == null) {
            throw new IllegalStateException("In-memory secret lost (restart?) or unknown: " + reference);
        }
        return value;
    }

    @Override
    public void delete(String reference) {
        values.remove(reference);
    }
}
