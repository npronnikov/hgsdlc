package ru.hgd.sdlc.application.auth.oidc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.exception.AccountDisabledException;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.IdentityLinkEntity;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Гибридная ролевая модель JWT-входа: токен с ролями — источник истины, токен
 * без ролевых клеймов (напр. ID-token от IAM Proxy) — остаётся роль из БД.
 */
@ExtendWith(MockitoExtension.class)
class OidcUserResolverTest {

    private static final String ISSUER = "https://idp.example/auth/realms/sigma";

    @Mock
    private UserRepository userRepository;
    @Mock
    private IdentityLinkRepository identityLinkRepository;

    private AuthProperties properties;
    private OidcUserResolver resolver;

    @BeforeEach
    void setUp() {
        properties = new AuthProperties();
        properties.getOidc().setRolesClaims(java.util.List.of("groups", "realm_access.roles"));
        resolver = new OidcUserResolver(userRepository, identityLinkRepository, properties);
    }

    private Jwt jwt(Map<String, Object> claims) {
        return new Jwt("token-value", Instant.now().minusSeconds(60), Instant.now().plusSeconds(600),
                Map.of("alg", "RS256"), claims);
    }

    private User dbUser(GlobalRole globalRole, boolean enabled) {
        return User.builder()
                .id(UUID.randomUUID())
                .username("12205385")
                .displayName("Тест")
                .globalRole(globalRole)
                .enabled(enabled)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void tokenWithoutRoleClaimsKeepsDbRole() {
        // IAM Proxy форвардит ID-token: identity есть, ролевых клеймов нет
        User linked = dbUser(GlobalRole.ADMIN, true);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385", "preferred_username", "12205385")));

        assertEquals(GlobalRole.ADMIN, resolved.getGlobalRole());
    }

    @Test
    void tokenRoleOverridesDbRole() {
        User linked = dbUser(GlobalRole.FLOW_CONFIGURATOR, true);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "groups", java.util.List.of("ADMIN"))));

        assertEquals(GlobalRole.ADMIN, resolved.getGlobalRole());
    }

    @Test
    void unmappedTokenRoleClearsDbRole() {
        // Роли в токене есть, но ни одна не маппится — IdP сказал «без роли»,
        // роль из БД не эскалируется
        User linked = dbUser(GlobalRole.ADMIN, true);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "groups", java.util.List.of("some_other_role"))));

        assertNull(resolved.getGlobalRole());
    }

    @Test
    void jitProvisionsUserWithTokenRole() {
        when(userRepository.findByIdentityLink(ISSUER, "11962353")).thenReturn(Optional.empty());
        when(userRepository.findByUsername("11962353")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(identityLinkRepository.findByUserIdAndIssuer(any(UUID.class), anyString()))
                .thenReturn(Optional.empty());
        when(identityLinkRepository.save(any(IdentityLinkEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "11962353",
                "preferred_username", "11962353",
                "groups", java.util.List.of("FLOW_CONFIGURATOR"))));

        assertEquals(GlobalRole.FLOW_CONFIGURATOR, resolved.getGlobalRole());
        assertEquals("11962353", resolved.getUsername());
    }

    @Test
    void disabledUserIsRejected() {
        User linked = dbUser(GlobalRole.ADMIN, false);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        assertThrows(AccountDisabledException.class, () -> resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385"))));
    }

    @Test
    void noIdentityLinkWithoutJitReturnsNull() {
        properties.getOidc().getJitProvision().setEnabled(false);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.empty());

        assertNull(resolver.resolve(jwt(Map.of("iss", ISSUER, "sub", "12205385"))));
    }

    @Test
    void jitWithoutRoleClaimsCreatesRolelessUser() {
        when(userRepository.findByIdentityLink(ISSUER, "61050242")).thenReturn(Optional.empty());
        when(userRepository.findByUsername("61050242")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(identityLinkRepository.findByUserIdAndIssuer(any(UUID.class), anyString()))
                .thenReturn(Optional.empty());
        when(identityLinkRepository.save(any(IdentityLinkEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "61050242", "preferred_username", "61050242")));

        assertNotNull(resolved);
        assertNull(resolved.getGlobalRole());
    }
}
