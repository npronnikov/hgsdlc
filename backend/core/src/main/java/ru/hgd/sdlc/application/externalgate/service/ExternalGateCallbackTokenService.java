package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

@Service
public class ExternalGateCallbackTokenService {
    private final SecureRandom random = new SecureRandom();

    public record IssuedToken(String plaintext, String hash) { }

    public IssuedToken issue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String plaintext = "hgdcb_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new IssuedToken(plaintext, hash(plaintext));
    }

    public boolean matches(String header, String expectedHash) {
        if (header == null || expectedHash == null || header.length() < 8
                || !header.regionMatches(true, 0, "Bearer", 0, 6) || header.charAt(6) != ' ') {
            return false;
        }
        int tokenStart = 7;
        while (tokenStart < header.length() && header.charAt(tokenStart) == ' ') {
            tokenStart++;
        }
        String token = header.substring(tokenStart);
        if (!token.matches("hgdcb_[A-Za-z0-9_-]{43}") || !expectedHash.matches("[0-9a-f]{64}")) {
            return false;
        }
        return MessageDigest.isEqual(
                HexFormat.of().parseHex(hash(token)), HexFormat.of().parseHex(expectedHash));
    }

    public String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
