package ru.hgd.sdlc.adapters.http.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyAuthentication;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyQueryUseCase;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class ApiKeyAuthFilter extends OncePerRequestFilter {
    private static final String AUTH_SCHEME = "ApiKey ";
    private static final int COALESCE_LIMIT = 10_000;

    private final ApiKeyQueryUseCase apiKeyQueryUseCase;
    private final UserActivityRecorder activityRecorder;
    private final Duration coalesceWindow;
    private final ServletRequestContextAdapter contextAdapter;
    private final ConcurrentHashMap<UUID, Instant> lastRecorded = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Instant> lastRejected = new ConcurrentHashMap<>();

    /**
     * @param activityRecorder  рекордер журнала действий; null — журнал в этом контексте не ведётся
     * @param contextAdapter    контекст запроса для событий журнала; null — журнал не ведётся
     */
    public ApiKeyAuthFilter(ApiKeyQueryUseCase apiKeyQueryUseCase,
                            UserActivityRecorder activityRecorder,
                            int coalesceSeconds,
                            ServletRequestContextAdapter contextAdapter) {
        this.apiKeyQueryUseCase = apiKeyQueryUseCase;
        this.activityRecorder = activityRecorder;
        this.coalesceWindow = Duration.ofSeconds(Math.max(1, coalesceSeconds));
        this.contextAdapter = contextAdapter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        ApiKeyAuthentication check = null;
        String rawToken = null;
        if (header != null && header.startsWith(AUTH_SCHEME)) {
            rawToken = header.substring(AUTH_SCHEME.length()).strip();
            check = apiKeyQueryUseCase.checkApiKey(rawToken);
            if (check.authenticated()) {
                ApiKeyEntity key = check.key();
                var auth = new UsernamePasswordAuthenticationToken(
                        new ApiKeyPrincipal(key),
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_API_KEY"))
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
                // у запроса по ключу нет сессии: в журнал идёт идентификатор самого ключа
                AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY, key.getId());
                recordKeyUsed(request, key);
            } else {
                // способ входа, который предъявили, виден и у отказа
                AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY,
                        check.key() == null ? null : check.key().getId());
            }
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            // код ответа известен только после обработки запроса
            if (check != null && !check.authenticated()) {
                recordRejectedKey(request, response.getStatus(), rawToken, check);
            }
        }
    }

    /**
     * Неудачная аутентификация по предъявленному ключу — того же ряда, что неудачный вход по паролю: подбор
     * и повторное использование отозванного ключа не должны проходить бесследно. Повторы сливаются по окну
     * (известный ключ — по идентификатору, неизвестный — по отпечатку предъявленной строки), иначе подбор
     * заливал бы журнал. Ответы 401 без предъявленного ключа (просроченные сессии) журнал не записывает.
     */
    private void recordRejectedKey(HttpServletRequest request, int status, String rawToken,
                                   ApiKeyAuthentication rejected) {
        // Журнал в этом контексте не собран (урезанные security-конфигурации) — ничего не пишем
        if (activityRecorder == null || contextAdapter == null) {
            return;
        }
        try {
            ApiKeyEntity key = rejected.key();
            // отпечаток, а не сама строка: предъявленное значение в памяти фильтра не хранится
            String coalesceKey = key != null ? "key:" + key.getId() : "token:" + ChecksumUtil.sha256(rawToken);
            Instant now = Instant.now();
            Instant last = lastRejected.get(coalesceKey);
            if (last != null && last.plus(coalesceWindow).isAfter(now)) {
                return;
            }
            if (lastRejected.size() >= COALESCE_LIMIT) {
                lastRejected.clear();
            }
            lastRejected.put(coalesceKey, now);
            String errorCode = switch (rejected.rejection()) {
                case MALFORMED, UNKNOWN -> "invalid_api_key";
                case INACTIVE -> key.getRevokedAt() != null ? "api_key_revoked" : "api_key_expired";
                case MISMATCH -> "api_key_mismatch";
            };
            activityRecorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.API_KEY_USED)
                    .action("api_key.authentication_failed")
                    .userId(key == null ? UserActivityRecord.ANONYMOUS : key.getCreatedBy())
                    .entityType("api_key")
                    .entityId(key == null ? null : key.getId().toString())
                    .entityTitle(key == null ? null : key.getName())
                    .result(ActivityResult.FAILURE)
                    .errorCode(errorCode)
                    .errorMessage("API key authentication failed: " + errorCode)
                    .details(java.util.Map.of("path", String.valueOf(request.getRequestURI()), "reason", errorCode))
                    .context(contextAdapter.of(request, status))
                    .build());
        } catch (RuntimeException auditFailure) {
            // Журнал не должен мешать запросу
            logKeyAuditFailure(auditFailure);
        }
    }

    /**
     * Ключ проверяется на каждом запросе — журнал не должен превращаться в лог опросов CI:
     * на один ключ пишется не более одного события за окно.
     */
    private void recordKeyUsed(HttpServletRequest request, ApiKeyEntity key) {
        // Журнал в этом контексте не собран (урезанные security-конфигурации) — ничего не пишем
        if (activityRecorder == null || contextAdapter == null) {
            return;
        }
        try {
            Instant now = Instant.now();
            Instant last = lastRecorded.get(key.getId());
            if (last != null && last.plus(coalesceWindow).isAfter(now)) {
                return;
            }
            if (lastRecorded.size() >= COALESCE_LIMIT) {
                lastRecorded.clear();
            }
            lastRecorded.put(key.getId(), now);
            activityRecorder.record(UserActivityRecord.builder()
                    .type(UserActivityType.API_KEY_USED)
                    .action("api_key.authenticated")
                    .userId(key.getCreatedBy())
                    .entityType("api_key")
                    .entityId(key.getId().toString())
                    .entityTitle(key.getName())
                    .onBehalfOf("api_key:" + key.getName())
                    .details(java.util.Map.of("path", String.valueOf(request.getRequestURI())))
                    .context(contextAdapter.of(request, null))
                    .build());
        } catch (RuntimeException auditFailure) {
            // Журнал не должен мешать аутентификации по ключу
            logKeyAuditFailure(auditFailure);
        }
    }

    private static void logKeyAuditFailure(RuntimeException auditFailure) {
        org.slf4j.LoggerFactory.getLogger(ApiKeyAuthFilter.class)
                .warn("user_activity_api_key_record_failed {}", auditFailure.toString());
    }

    public record ApiKeyPrincipal(ApiKeyEntity apiKey) {
        public java.util.Set<String> allowedProjectIds() {
            return apiKey.getAllowedProjectIds();
        }
    }
}
