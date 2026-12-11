package ru.hgd.sdlc.application.auth.oidc;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * События журнала действий для входа через внешнего провайдера. У JWT нет сессии в базе —
 * сессией считается срок жизни токена: первый запрос с токеном записывается как вход,
 * пока токен действует, повторов нет. В памяти — только отпечаток токена, не сам токен.
 */
@Service
public class OidcLoginJournal {

    static final int MAX_TRACKED_TOKENS = 4096;

    private final UserActivityRecorder recorder;
    private final Map<String, Instant> loginsByToken = new ConcurrentHashMap<>();

    public OidcLoginJournal(UserActivityRecorder recorder) {
        this.recorder = recorder;
    }

    public void loggedIn(User user, Jwt jwt) {
        Instant now = Instant.now();
        String fingerprint = fingerprint(jwt.getTokenValue());
        Instant seen = loginsByToken.get(fingerprint);
        boolean valid = jwt.getExpiresAt() == null || jwt.getExpiresAt().isAfter(now);
        if (seen != null && valid) {
            return;
        }
        if (loginsByToken.size() >= MAX_TRACKED_TOKENS) {
            loginsByToken.clear();
        }
        loginsByToken.put(fingerprint, now);
        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN)
                .action("auth.login")
                .userId(user.getUsername())
                .displayName(user.getDisplayName())
                .entityType("auth_session")
                .details(jwt.getExpiresAt() == null ? Map.of() : Map.of("token_expires_at", jwt.getExpiresAt().toString()))
                .build());
    }

    /** Провайдер удостоверил личность, приложение не пустило: учётная запись отключена или неизвестна. */
    public void loginRejected(String reason) {
        recorder.recordIndependent(UserActivityRecord.builder()
                .type(UserActivityType.LOGIN_FAILED)
                .action("auth.login")
                .result(ActivityResult.DENIED)
                .errorCode(reason)
                .build());
    }

    /** Первое появление учётной записи — её создал провайдер при первом входе, а не администратор. */
    public void accountProvisioned(User user, String issuer) {
        recorder.record(UserActivityRecord.builder()
                .type(UserActivityType.ADMIN_USER_CHANGED)
                .action("admin.user.jit_created")
                .userId(user.getUsername())
                .displayName(user.getDisplayName())
                .entityType("user")
                .entityId(user.getId() == null ? null : user.getId().toString())
                .entityTitle(user.getUsername())
                .details(Map.of("global_role", String.valueOf(user.getGlobalRole()), "issuer", String.valueOf(issuer)))
                .build());
    }

    private static String fingerprint(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
