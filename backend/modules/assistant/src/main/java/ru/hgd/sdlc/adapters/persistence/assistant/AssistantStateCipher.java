package ru.hgd.sdlc.adapters.persistence.assistant;

import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/** The native state can contain private conversation data. Bind it to this chat and checkpoint. */
final class AssistantStateCipher {
    private static final int NONCE_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final String key;

    AssistantStateCipher(String key) {
        this.key = key;
    }

    String encrypt(UUID id, long revision, byte[] input) {
        if (input == null || input.length == 0) return null;
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] sealed = transform(Cipher.ENCRYPT_MODE, id, revision, nonce, input);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + sealed.length)
                .put(nonce).put(sealed).array());
    }

    byte[] decrypt(UUID id, long revision, String encoded) {
        if (encoded == null) return new byte[0];
        ByteBuffer data;
        try {
            data = ByteBuffer.wrap(Base64.getDecoder().decode(encoded));
        } catch (IllegalArgumentException ex) {
            throw unavailable();
        }
        if (data.remaining() < NONCE_BYTES + 16) throw unavailable();
        byte[] nonce = new byte[NONCE_BYTES];
        data.get(nonce);
        byte[] sealed = new byte[data.remaining()];
        data.get(sealed);
        return transform(Cipher.DECRYPT_MODE, id, revision, nonce, sealed);
    }

    private byte[] transform(int mode, UUID id, long revision, byte[] nonce, byte[] input) {
        try {
            byte[] decoded = Base64.getDecoder().decode(key.trim());
            if (decoded.length != 32) throw unavailable();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(decoded, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(("assistant-session-v1:" + id + ":" + revision).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(input);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw unavailable();
        }
    }

    private static AcpRuntimeException unavailable() {
        return new AcpRuntimeException("ACP_ASSISTANT_CHECKPOINT_FAILED", "Assistant state is unavailable");
    }
}
