package ru.hgd.sdlc.adapters.persistence.externalgate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateSecretRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.domain.externalgate.ExternalGateSecretEntity;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/**
 * Серверное хранилище секретов: AES-256-GCM, шифротекст в БД, master key —
 * только вне БД (env HGSDLC_SECRET_STORE_ENCRYPTION_KEY, base64 из 32 байт). Потеря ключа
 * означает повторный ввод токенов командами: восстановления нет.
 */
public class EncryptedDbSecretStore implements SecretStorePort {
    private static final Logger log = LoggerFactory.getLogger(EncryptedDbSecretStore.class);
    private static final String REF_PREFIX = "encdb://";
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;

    private final ExternalGateSecretRepository repository;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public EncryptedDbSecretStore(ExternalGateSecretRepository repository, byte[] masterKey) {
        if (masterKey == null || masterKey.length != 32) {
            throw new IllegalArgumentException("Master key must be exactly 32 bytes for AES-256-GCM");
        }
        this.repository = repository;
        this.key = new SecretKeySpec(masterKey, "AES");
    }

    @Override
    public String store(byte[] value) {
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(value);
            ByteBuffer buffer = ByteBuffer.allocate(iv.length + ciphertext.length);
            buffer.put(iv).put(ciphertext);
            String encoded = "v1:" + Base64.getEncoder().encodeToString(buffer.array());
            UUID id = UUID.randomUUID();
            repository.save(ExternalGateSecretEntity.builder()
                    .id(id)
                    .ciphertext(encoded)
                    .createdAt(java.time.Instant.now())
                    .build());
            return REF_PREFIX + id;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to store secret: " + ex.getMessage(), ex);
        }
    }

    @Override
    public byte[] resolve(String reference) {
        UUID id = parseRef(reference);
        String encoded = repository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Secret not found: " + reference))
                .getCiphertext();
        try {
            if (!encoded.startsWith("v1:")) {
                throw new IllegalStateException("Unknown secret ciphertext format");
            }
            byte[] ivAndCt = Base64.getDecoder().decode(encoded.substring(3));
            byte[] iv = new byte[GCM_IV_BYTES];
            byte[] ct = new byte[ivAndCt.length - GCM_IV_BYTES];
            System.arraycopy(ivAndCt, 0, iv, 0, GCM_IV_BYTES);
            System.arraycopy(ivAndCt, GCM_IV_BYTES, ct, 0, ct.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            return cipher.doFinal(ct);
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("secret_decrypt_failed ref={}", reference);
            throw new IllegalStateException("Failed to decrypt secret");
        }
    }

    @Override
    public void delete(String reference) {
        // После обновления mem:// может остаться в конфигурации адаптера, но его
        // значение уже исчезло вместе со старым процессом. Удалять физически нечего.
        if (reference != null && reference.startsWith("mem://")) {
            return;
        }
        repository.deleteById(parseRef(reference));
    }

    private UUID parseRef(String reference) {
        if (reference == null || !reference.startsWith(REF_PREFIX)) {
            throw new IllegalStateException("Not an encdb secret reference: " + reference);
        }
        try {
            return UUID.fromString(reference.substring(REF_PREFIX.length()));
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Malformed secret reference");
        }
    }

    public static byte[] decodeMasterKey(String base64) {
        byte[] key = Base64.getDecoder().decode(base64.trim());
        if (key.length != 32) {
            throw new IllegalArgumentException("HGSDLC_SECRET_STORE_ENCRYPTION_KEY must decode to 32 bytes");
        }
        return key;
    }

    static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
