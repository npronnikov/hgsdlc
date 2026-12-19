package ru.hgd.sdlc.adapters.rest.events;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ForbiddenException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/** A bounded-time authorization lease shared by all subscriptions of the same credential. */
public final class RunStreamAccess implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(RunStreamAccess.class);
    public static final String ENABLED_KEY = SettingsService.RUN_EVENTS_ENABLED_KEY;
    private static final Duration POLICY_TTL = Duration.ofSeconds(2);
    private static final Duration AUTH_TTL = Duration.ofSeconds(5);
    private final AuthQueryUseCase auth;
    private final AuthorizationService authorization;
    private final ProjectAccess projectAccess;
    private final ObjectProvider<JwtDecoder> jwtDecoder;
    private final OidcUserResolver oidc;
    private final WorkerSettingQueries settings;
    private final ConcurrentMap<String, Lease> leases = new ConcurrentHashMap<>();
    private final ScheduledExecutorService refresh = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("run-event-authorization").factory());
    private volatile long policyExpiresAt;
    private volatile boolean policyLoaded;
    private volatile boolean enabled;

    public RunStreamAccess(AuthQueryUseCase auth, AuthorizationService authorization, ProjectAccess projectAccess,
                           ObjectProvider<JwtDecoder> jwtDecoder,
                           OidcUserResolver oidc, WorkerSettingQueries settings) {
        this.auth = auth;
        this.authorization = authorization;
        this.projectAccess = projectAccess;
        this.jwtDecoder = jwtDecoder;
        this.oidc = oidc;
        this.settings = settings;
        refresh.scheduleWithFixedDelay(this::revalidate, 2, 2, TimeUnit.SECONDS);
    }

    public boolean enabled() {
        if (!policyLoaded || System.nanoTime() >= policyExpiresAt) {
            refreshPolicy();
        }
        return enabled;
    }

    private synchronized void refreshPolicy() {
        if (policyLoaded && System.nanoTime() < policyExpiresAt) {
            return;
        }
        try {
            enabled = settings.findById(ENABLED_KEY)
                    .map(setting -> Boolean.parseBoolean(setting.getSettingValue())).orElse(false);
        } catch (RuntimeException failure) {
            enabled = false;
            log.warn("Run event stream policy read failed: {}", failure.getClass().getSimpleName());
        }
        policyExpiresAt = System.nanoTime() + POLICY_TTL.toNanos();
        policyLoaded = true;
    }

    public Handle acquire(User principal, String header) {
        if (principal == null || !principal.isEnabled() || header == null || !header.startsWith("Bearer ")) {
            throw new ForbiddenException("A signed-in user is required to subscribe to Run events");
        }
        String token = header.substring("Bearer ".length());
        if (token.isBlank()) {
            throw new ForbiddenException("A signed-in user is required to subscribe to Run events");
        }
        String key = digest(token);
        var superseded = new AtomicReference<Lease>();
        Lease lease = leases.compute(key, (ignored, existing) -> {
            boolean platform = authorization.isPlatformOperator(principal);
            Set<String> roles = principal.getEffectiveRoles().stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
            if (existing != null && existing.active() && existing.scope.userId().equals(principal.getId())
                    && existing.scope.platform() == platform && existing.scope.roles().equals(roles)
                    && (platform || Objects.equals(existing.scope.teamId(), principal.getTeamId()))) {
                existing.references++;
                return existing;
            }
            // HTTP authentication already checked the token. Capture the current project/role scope.
            superseded.set(existing);
            return new Lease(key, token, principal, scope(principal));
        });
        if (superseded.get() != null) {
            superseded.get().invalidate();
        }
        return new Handle(lease);
    }

    private Scope scope(User user) {
        authorization.requireAuthenticated(user, "Authentication is required to subscribe to Run events");
        boolean platform = authorization.isPlatformOperator(user);
        UUID teamId = platform ? null : authorization.requireTeamId(user);
        Set<UUID> projects = platform ? Set.of() : projectAccess.listAccessibleProjects(user).stream()
                .map(Project::getId).collect(Collectors.toUnmodifiableSet());
        Set<String> roles = user.getEffectiveRoles().stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());
        return new Scope(user.getId(), teamId, platform, roles, projects);
    }

    private void revalidate() {
        if (leases.isEmpty()) {
            return;
        }
        if (!enabled()) {
            leases.values().forEach(Lease::invalidate);
            return;
        }
        for (Lease lease : leases.values()) {
            if (!lease.valid.get()) {
                continue;
            }
            try {
                User current = authenticate(lease.token);
                if (current == null || !current.isEnabled() || !lease.scope.equals(scope(current))) {
                    lease.invalidate();
                    continue;
                }
                lease.actor = current;
                lease.validUntil = System.nanoTime() + AUTH_TTL.toNanos();
            } catch (RuntimeException unavailable) {
                // A failed authorization refresh is not permission to deliver queued protected frames.
                lease.invalidate();
            }
        }
    }

    private User authenticate(String token) {
        if (token.length() >= 5 && token.chars().filter(c -> c == '.').count() == 2) {
            JwtDecoder decoder = jwtDecoder.getIfAvailable();
            if (decoder == null) {
                return null;
            }
            var jwt = decoder.decode(token);
            Instant expiry = jwt.getExpiresAt();
            if (expiry != null && !expiry.isAfter(Instant.now())) {
                return null;
            }
            return oidc.resolve(jwt);
        }
        return auth.authenticate(token);
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }

    @Override
    public void close() {
        refresh.shutdownNow();
        leases.values().forEach(Lease::invalidate);
        leases.clear();
    }

    public record Scope(UUID userId, UUID teamId, boolean platform, Set<String> roles, Set<UUID> projects) {
        public boolean allows(UUID projectId) {
            return platform || projects.contains(projectId);
        }
        public boolean allows(UUID projectId, UUID currentTeamId) {
            return platform || Objects.equals(teamId, currentTeamId) && projects.contains(projectId);
        }
    }

    public final class Handle implements AutoCloseable {
        private final Lease lease;
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile Runnable invalidator;

        private Handle(Lease lease) {
            this.lease = lease;
        }

        public Scope scope() {
            return lease.scope;
        }

        public User actor() {
            return lease.actor;
        }

        public boolean active() {
            return !closed.get() && lease.active() && enabled;
        }

        public void onInvalidation(Runnable callback) {
            invalidator = callback;
            lease.invalidators.add(callback);
            if (!active()) {
                lease.invalidators.remove(callback);
                callback.run();
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            Runnable callback = invalidator;
            if (callback != null) {
                lease.invalidators.remove(callback);
            }
            leases.computeIfPresent(lease.key, (key, current) -> {
                if (current != lease) {
                    return current;
                }
                return --current.references == 0 ? null : current;
            });
        }
    }

    private static final class Lease {
        private final String key;
        private final String token;
        private final Scope scope;
        private final AtomicBoolean valid = new AtomicBoolean(true);
        private final CopyOnWriteArrayList<Runnable> invalidators = new CopyOnWriteArrayList<>();
        private volatile long validUntil = System.nanoTime() + AUTH_TTL.toNanos();
        private volatile User actor;
        // Only mutated from ConcurrentHashMap.compute for this credential.
        private int references = 1;

        private Lease(String key, String token, User actor, Scope scope) {
            this.key = key;
            this.token = token;
            this.actor = actor;
            this.scope = scope;
        }

        private boolean active() {
            return valid.get() && System.nanoTime() < validUntil;
        }

        private void invalidate() {
            if (valid.compareAndSet(true, false)) {
                for (Runnable invalidator : invalidators) {
                    try {
                        invalidator.run();
                    } catch (RuntimeException failure) {
                        log.debug("Run event subscription cleanup failed: {}", failure.getClass().getSimpleName());
                    }
                }
            }
        }
    }
}
