package ru.hgd.sdlc.application.auth.oidc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.IdentityCommandRoleCondition;
import ru.hgd.sdlc.application.auth.exception.AccountDisabledException;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.IdentityLinkEntity;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * JWT внешнего IdP → domain User. Identity — линк (issuer, subject) из
 * user_identity_links; глобальная роль — из клеймов токена (роль токена —
 * источник истины для OIDC-входа), командная роль и команда — из БД.
 * Ничего не знает о конкретных провайдерах: issuer/claims/маппинг — конфиг.
 */
@Service("oidcUserResolver")
public class OidcUserResolver {
    private static final Logger log = LoggerFactory.getLogger(OidcUserResolver.class);
    /** Совпадает с длиной колонки users.username. */
    private static final int USERNAME_MAX_LENGTH = 128;
    private static final int DISPLAY_NAME_MAX_LENGTH = 255;

    private final UserRepository userRepository;
    private final IdentityLinkRepository identityLinkRepository;
    private final AuthProperties properties;
    private final boolean allowProvision;
    private final OidcLoginJournal loginJournal;

    public OidcUserResolver(
            UserRepository userRepository,
            IdentityLinkRepository identityLinkRepository,
            AuthProperties properties,
            OidcLoginJournal loginJournal
    ) {
        this(userRepository, identityLinkRepository, properties, true, loginJournal);
    }

    @Autowired
    public OidcUserResolver(UserRepository userRepository, IdentityLinkRepository identityLinkRepository,
                            AuthProperties properties, Environment environment,
                            OidcLoginJournal loginJournal) {
        this(userRepository, identityLinkRepository, properties,
                IdentityCommandRoleCondition.commandsAvailable(environment), loginJournal);
    }

    private OidcUserResolver(UserRepository userRepository, IdentityLinkRepository identityLinkRepository,
                             AuthProperties properties, boolean allowProvision, OidcLoginJournal loginJournal) {
        this.userRepository = userRepository;
        this.identityLinkRepository = identityLinkRepository;
        this.properties = properties;
        this.allowProvision = allowProvision;
        this.loginJournal = loginJournal;
    }

    /**
     * @return пользователь для SecurityContext; {@code null} — identity неизвестен
     *         и JIT выключен (токен валиден, но не аутентифицирует)
     * @throws AccountDisabledException аккаунт отключён после выпуска токена
     */
    @Transactional
    public User resolve(Jwt jwt) {
        String issuer = jwt.getClaimAsString("iss");
        String subject = jwt.getSubject();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            return null;
        }
        AuthProperties.OidcProperties oidc = properties.getOidc();
        ExtractedRoles extracted = extractTokenRoles(jwt, oidc);
        GlobalRole tokenGlobalRole = mapTokenRoles(extracted.roles(), oidc);

        User user = userRepository.findByIdentityLink(issuer, subject).orElse(null);
        if (user == null) {
            if (!allowProvision || !oidc.getJitProvision().isEnabled()) {
                log.warn("OIDC login rejected: no identity link for sub={} and JIT provisioning is disabled",
                        TextUtil.singleLine(subject));
                loginJournal.loginRejected("identity_not_linked");
                return null;
            }
            boolean[] provisioned = new boolean[1];
            user = provision(jwt, issuer, subject, tokenGlobalRole, oidc, provisioned);
            if (provisioned[0]) {
                loginJournal.accountProvisioned(user, issuer);
            }
        }
        if (!user.isEnabled()) {
            log.warn("OIDC login denied: user disabled for username={}", user.getUsername());
            loginJournal.loginRejected("user_disabled");
            throw new AccountDisabledException("User is disabled");
        }
        return withTokenGlobalRole(user, tokenGlobalRole, extracted.claimsPresent());
    }

    /** Первый вход: линка нет — создаём пользователя (или линкуем существующего с тем же username). */
    private User provision(Jwt jwt, String issuer, String subject, GlobalRole tokenGlobalRole,
                           AuthProperties.OidcProperties oidc, boolean[] provisioned) {
        String username = normalizeUsername(jwt.getClaimAsString(oidc.getUsernameClaim()), subject);
        String displayName = normalizeDisplayName(jwt.getClaimAsString(oidc.getDisplayNameClaim()), username);
        // Существующий пользователь с тем же username — тот же человек (домен имён
        // контролирует IdP): линкуем его, нового не создаём.
        User user = userRepository.findByUsername(username).orElseGet(() -> {
            Set<Role> legacyRoles = RoleAssignments.legacyRoles(tokenGlobalRole, null);
            User created = User.builder()
                    .id(UUID.randomUUID())
                    .username(username)
                    .displayName(displayName)
                    .globalRole(tokenGlobalRole)
                    .roles(new HashSet<>(legacyRoles))
                    // role=null при пустом legacyRoles: primaryRole(Set.of()) даёт
                    // FLOW_CONFIGURATOR по умолчанию — безмолевому JIT-пользователю
                    // нужен минимальный доступ, а не роль конфигуратора
                    .role(legacyRoles.isEmpty() ? null : RoleAssignments.primaryRole(legacyRoles))
                    .enabled(true)
                    .createdAt(Instant.now())
                    .build();
            log.info("OIDC JIT-provisioned user: username={}, subject={}", username, TextUtil.singleLine(subject));
            provisioned[0] = true;
            return userRepository.save(created);
        });
        linkIdentity(user, issuer, subject);
        return user;
    }

    /** Линк (issuer, subject); на пользователя — один линк на issuer (UNIQUE(user_id, issuer)),
     *  перевыпущенный IdP-ом subject обновляет существующий линк. */
    private void linkIdentity(User user, String issuer, String subject) {
        IdentityLinkEntity existing = identityLinkRepository
                .findByUserIdAndIssuer(user.getId(), issuer)
                .orElse(null);
        if (existing == null) {
            identityLinkRepository.save(IdentityLinkEntity.builder()
                    .id(UUID.randomUUID())
                    .userId(user.getId())
                    .issuer(issuer)
                    .subject(subject)
                    .linkedAt(Instant.now())
                    .build());
        } else if (!subject.equals(existing.getSubject())) {
            existing.setSubject(subject);
            identityLinkRepository.save(existing);
        }
    }

    /**
     * Роли из клеймов + факт наличия ролевых клеймов. Служебные роли отфильтрованы
     * по ignored-role-patterns. claimsPresent=false — ни один из настроенных
     * claim-путей не найден (IdP без ролевого маппера). claimsPresent=true при
     * пустом наборе — IdP явно прислал «без ролей» (все отозваны или ушли в
     * ignored-паттерны): это отзыв, а не «клеймов нет».
     */
    record ExtractedRoles(Set<String> roles, boolean claimsPresent) {
    }

    ExtractedRoles extractTokenRoles(Jwt jwt, AuthProperties.OidcProperties oidc) {
        Set<String> tokenRoles = new LinkedHashSet<>();
        boolean claimsPresent = false;
        for (String claimPath : oidc.getRolesClaims()) {
            Object value = navigateClaims(jwt.getClaims(), claimPath);
            if (value instanceof Collection<?> collection) {
                claimsPresent = true;
                collection.forEach(item -> {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        tokenRoles.add(String.valueOf(item));
                    }
                });
            } else if (value instanceof String string && !string.isBlank()) {
                claimsPresent = true;
                tokenRoles.add(string);
            }
        }
        tokenRoles.removeIf(role -> matchesAnyPattern(role, oidc.getIgnoredRolePatterns()));
        return new ExtractedRoles(tokenRoles, claimsPresent);
    }

    /** Роли токена → GlobalRole: role-map (если задан) — единственный источник
     *  маппинга, иначе прямое совпадение имён; неизвестные роли игнорируются.
     *  При нескольких совпадениях приоритет по порядку объявления enum (ADMIN выше). */
    private GlobalRole mapTokenRoles(Set<String> tokenRoles, AuthProperties.OidcProperties oidc) {
        if (tokenRoles.isEmpty()) {
            return null;
        }
        Map<String, GlobalRole> roleMap = oidc.getRoleMap();
        for (GlobalRole candidate : GlobalRole.values()) {
            for (String tokenRole : tokenRoles) {
                if (!roleMap.isEmpty() ? candidate == roleMap.get(tokenRole)
                        : candidate.name().equalsIgnoreCase(tokenRole)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /** dot-path навигация по вложенным claim-объектам (напр. realm_access.roles). */
    private Object navigateClaims(Map<String, Object> claims, String dotPath) {
        Object current = claims;
        for (String segment : dotPath.split("\\.")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    /** Glob-паттерны игнорируемых ролей: '*' — любая последовательность. */
    private boolean matchesAnyPattern(String role, List<String> patterns) {
        for (String pattern : patterns) {
            String regex = Arrays.stream(pattern.split("\\*", -1))
                    .map(Pattern::quote)
                    .collect(Collectors.joining(".*"));
            if (role.matches(regex)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Роль из токена перекрывает глобальную роль из БД, но только когда IdP
     * вообще прислал ролевые клеймы (claimsPresent). Токен без ролевых клеймов
     * (IdP без ролевого маппера) — остаётся роль, назначенная в БД; перекрытие
     * null'ом гллушило бы её для всех таких входов. Когда клеймы есть — роли
     * токена источник истины: principal получает согласованные поля, включая
     * legacy roles/role — иначе getEffectiveRoles() при globalRole=null
     * откатился бы к старым ролям из БД и вернул бы отозванные полномочия.
     * Сущность управляемая (@Transactional-сессия): мутация уехала бы в UPDATE
     * на коммите, поэтому возвращаем отсоединённую копию principal'а
     * (по значению полей), БД не трогаем.
     */
    private User withTokenGlobalRole(User user, GlobalRole tokenGlobalRole, boolean claimsPresent) {
        if (!claimsPresent) {
            return user;
        }
        Set<Role> effectiveLegacy = RoleAssignments.legacyRoles(tokenGlobalRole, user.getTeamRole());
        return User.builder()
                .id(user.getId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .globalRole(tokenGlobalRole)
                .teamRole(user.getTeamRole())
                .teamId(user.getTeamId())
                .roles(new HashSet<>(effectiveLegacy))
                .role(effectiveLegacy.isEmpty() ? null : RoleAssignments.primaryRole(effectiveLegacy))
                .passwordHash(user.getPasswordHash())
                .enabled(user.isEnabled())
                .createdAt(user.getCreatedAt())
                .build();
    }

    /** username для JIT: клейм → fallback на subject; lowercase (политика имён
     *  приложения), без валидации pattern'ом — домен имён контролирует IdP. */
    private String normalizeUsername(String claimValue, String subject) {
        String value = claimValue == null ? "" : claimValue.trim();
        if (value.isEmpty()) {
            value = subject;
        }
        value = value.toLowerCase(Locale.ROOT);
        return value.length() > USERNAME_MAX_LENGTH ? value.substring(0, USERNAME_MAX_LENGTH) : value;
    }

    private String normalizeDisplayName(String claimValue, String fallback) {
        String value = claimValue == null ? "" : claimValue.trim();
        if (value.isEmpty()) {
            value = fallback;
        }
        return value.length() > DISPLAY_NAME_MAX_LENGTH
                ? value.substring(0, DISPLAY_NAME_MAX_LENGTH) : value;
    }
}
