package ru.hgd.sdlc.application.assistant.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public interface ContextDedup {

    boolean seen(String hash);

    void record(String hash, int bodyChars);

    default boolean shouldSkip(String hash, int bodyChars) {
        return seen(hash);
    }

    // Whole-run freshness gate: the caller skips an entire fetch chain when the run's cheap
    // freshness token is unchanged. Routes through shouldSkip/record with a "large block"
    // profile so margin/staleness semantics stay identical to a single big block.
    default boolean shouldSkipRun(String hash) {
        return shouldSkip(hash, Integer.MAX_VALUE);
    }

    default void recordRun(String hash) {
        record(hash, 0);
    }

    // SHA-256 of source+id+body truncated to 128-bit; source+id prefix makes equal bodies from different entities hash distinctly.
    static String blockHash(String source, String id, String body) {
        // Fields joined with \u0001 so entity boundaries are unambiguous: bare
        // concatenation makes ("flow","1","2body"), ("flow","12","body") and
        // ("flow","12body","") all hash "flow12body" and collide.
        String key = (source == null ? "" : source)
                + "\u0001" + (id == null ? "" : id)
                + "\u0001" + (body == null ? "" : body);
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
        byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(32);
        for (int i = 0; i < 16; i++) {
            sb.append(Character.forDigit((digest[i] >> 4) & 0xF, 16));
            sb.append(Character.forDigit(digest[i] & 0xF, 16));
        }
        return sb.toString();
    }
}
