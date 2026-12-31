package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.security.access.AccessDeniedException;
import ru.hgd.sdlc.application.auth.port.in.WorkerSessionQuery;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.User;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Internal proof for one exact read. The JSON bytes bind the resource and the worker incarnation. */
public final class WorkerOwnerReadProof {
    static final String SCHEME = "OwnerRead ";
    static final int MAX_REQUEST_BYTES = 16384;
    private static final String LABEL = "HGSDLC internal owner read v1";
    private static final String PREFIX = "/internal/worker/runs/";
    private static final Set<String> OPERATIONS = Set.of("node-log", "gate-changes", "gate-diff", "artifact-download", "confirm-gate-context");
    private static final int MAX_AGE_SECONDS = 30;

    private final byte[] key;
    private final WorkerSessionQuery sessions;
    private final AuthorizationViews access;

    public WorkerOwnerReadProof(String encryptionKey, WorkerSessionQuery sessions, AuthorizationViews access) {
        byte[] source = encryptionKey == null || encryptionKey.isBlank() ? new byte[0]
                : Base64.getDecoder().decode(encryptionKey);
        this.key = source.length == 32 ? authenticate(source, LABEL.getBytes(UTF_8), new byte[0]) : null;
        this.sessions = sessions;
        this.access = access;
    }

    public String sign(ApiKeyPrincipal principal, String path, byte[] body) {
        if (principal.keyType() != ApiKeyActor.Type.USER || key == null || body.length > MAX_REQUEST_BYTES) {
            throw denied();
        }
        UUID id = principal.apiKey().getId();
        UUID user = principal.actorUserId();
        authorize(id, user, path);
        String facts = id + ":" + user + ":" + Instant.now().getEpochSecond();
        return SCHEME + facts + ":" + Base64.getUrlEncoder().withoutPadding().encodeToString(sign(path, facts, body));
    }

    User verify(String header, String path, byte[] body) {
        if (key == null || !header.startsWith(SCHEME) || body.length > MAX_REQUEST_BYTES) {
            throw denied();
        }
        String[] parts = header.substring(SCHEME.length()).split(":", -1);
        if (parts.length != 4) {
            throw denied();
        }
        String facts = parts[0] + ":" + parts[1] + ":" + parts[2];
        if (!MessageDigest.isEqual(sign(path, facts, body), Base64.getUrlDecoder().decode(parts[3]))) {
            throw denied();
        }
        long now = Instant.now().getEpochSecond();
        long issued = Long.parseLong(parts[2]);
        if (issued > now + 5 || issued < now - MAX_AGE_SECONDS) {
            throw denied();
        }
        return authorize(UUID.fromString(parts[0]), UUID.fromString(parts[1]), path);
    }

    private User authorize(UUID keyId, UUID userId, String path) {
        int slash = path.lastIndexOf('/');
        if (!path.startsWith(PREFIX) || slash != PREFIX.length() + 36 || !OPERATIONS.contains(path.substring(slash + 1))) {
            throw denied();
        }
        UUID runId = UUID.fromString(path.substring(PREFIX.length(), slash));
        var current = sessions.authenticateOwnerRead(keyId, userId);
        if (current == null || !current.user().isEnabled() || !userId.equals(current.user().getId())) {
            throw denied();
        }
        var run = access.requireRunViewSnapshot(runId, current.user());
        if (!current.projectIds().contains(run.projectId().toString())) {
            throw denied();
        }
        return current.user();
    }

    private byte[] sign(String path, String facts, byte[] body) {
        return authenticate(key, ("POST\n" + path + "\n" + facts + "\n").getBytes(UTF_8), body);
    }

    private static byte[] authenticate(byte[] secret, byte[] binding, byte[] body) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(binding);
            return mac.doFinal(body);
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Owner read authentication unavailable", unavailable);
        }
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Worker owner read denied");
    }
}
