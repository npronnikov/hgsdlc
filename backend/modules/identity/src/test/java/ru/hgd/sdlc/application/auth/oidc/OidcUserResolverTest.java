package ru.hgd.sdlc.application.auth.oidc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.mock.env.MockEnvironment;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.exception.AccountDisabledException;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.IdentityLinkEntity;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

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
    @Mock
    private UserActivityRecorder recorder;

    private AuthProperties properties;
    private OidcUserResolver resolver;

    @BeforeEach
    void setUp() {
        properties = new AuthProperties();
        properties.getOidc().setRolesClaims(java.util.List.of("groups", "realm_access.roles"));
        resolver = new OidcUserResolver(userRepository, identityLinkRepository, properties,
                new OidcLoginJournal(recorder));
    }

    private Jwt jwt(Map<String, Object> claims) {
        return new Jwt("token-value", Instant.now().minusSeconds(60), Instant.now().plusSeconds(600),
                Map.of("alg", "RS256"), claims);
    }

    private User dbUser(GlobalRole globalRole, boolean enabled) {
        return dbUser(globalRole, enabled, java.util.Set.of());
    }

    /** Пользователь с заполненными legacy-полями (как до миграции глобальных ролей
     *  и как их пишет JIT при создании): getEffectiveRoles() при globalRole=null
     *  откатывается именно к ним. */
    private User dbUser(GlobalRole globalRole, boolean enabled, java.util.Set<Role> legacyRoles) {
        return User.builder()
                .id(UUID.randomUUID())
                .username("12205385")
                .displayName("Тест")
                .globalRole(globalRole)
                .roles(new java.util.HashSet<>(legacyRoles))
                .role(legacyRoles.isEmpty() ? null : RoleAssignments.primaryRole(legacyRoles))
                .enabled(enabled)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    void productionWorkerAuthenticatesOnlyLinkedIdentityEvenWhenJitEnabled() {
        properties.getOidc().getJitProvision().setEnabled(true);
        var worker = new OidcUserResolver(userRepository, identityLinkRepository, properties,
                new MockEnvironment().withProperty("hgsdlc.application.role", "worker"),
                new OidcLoginJournal(recorder));
        var token = jwt(Map.of("iss", ISSUER, "sub", "12205385", "groups", java.util.List.of("ADMIN")));
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.empty());
        assertNull(worker.resolve(token));
        verifyNoInteractions(identityLinkRepository);
        User linked = dbUser(GlobalRole.FLOW_CONFIGURATOR, true);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));
        assertEquals(GlobalRole.ADMIN, worker.resolve(token).getGlobalRole());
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
    void serviceRolesOnlyTokenRevokesDbRole() {
        // Отзыв всех ролей в Keycloak: клейм realm_access.roles остался, но
        // содержит только служебные роли (default-roles-*, offline_access,
        // uma_authorization). После фильтра пусто — это «ролей нет», а не
        // «клеймов нет»: DB-роль ADMIN отзывается.
        User linked = dbUser(GlobalRole.ADMIN, true);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "realm_access", Map.of("roles", java.util.List.of(
                        "default-roles-hgsdlc", "offline_access", "uma_authorization")))));

        assertNull(resolved.getGlobalRole());
        assertTrue(resolved.getEffectiveRoles().isEmpty());
    }

    @Test
    void emptyRolesClaimRevokesDbRole() {
        // Клейм есть, но пустой список — IdP явно сказал «без ролей»
        User linked = dbUser(GlobalRole.ADMIN, true);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "groups", java.util.List.of())));

        assertNull(resolved.getGlobalRole());
        assertTrue(resolved.getEffectiveRoles().isEmpty());
    }

    @Test
    void unmappedTokenRoleDoesNotFallBackToLegacyDbRoles() {
        // Legacy-поля БД (roles={ADMIN}) не должны воскрешать полномочия,
        // когда токен прислал роли, не маппящиеся ни в одну глобальную
        User linked = dbUser(null, true, java.util.Set.of(Role.ADMIN));
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "groups", java.util.List.of("some_other_role"))));

        assertNull(resolved.getGlobalRole());
        assertTrue(resolved.getEffectiveRoles().isEmpty());
    }

    @Test
    void mappedTokenRoleDoesNotKeepStaleLegacyRoles() {
        // Даунгрейд ADMIN → FLOW_CONFIGURATOR в IdP: legacy-набор БД тоже
        // пересобирается, ADMIN не остаётся ни в effective-ролях, ни в скалярном
        // role (его читает /auth/me через AuthRestMapper)
        User linked = dbUser(GlobalRole.ADMIN, true, java.util.Set.of(Role.ADMIN));
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "groups", java.util.List.of("FLOW_CONFIGURATOR"))));

        assertEquals(GlobalRole.FLOW_CONFIGURATOR, resolved.getGlobalRole());
        assertEquals(java.util.Set.of(Role.FLOW_CONFIGURATOR), resolved.getEffectiveRoles());
        assertEquals(Role.FLOW_CONFIGURATOR, resolved.getRole());
    }

    @Test
    void revokedGlobalRoleKeepsOnlyTeamRole() {
        // Отзыв глобальной роли в IdP не трогает командную: effective — ровно
        // командная роль, не пусто (пользователь команды остаётся в команде)
        // и не эскалация глобальной из БД
        User linked = User.builder()
                .id(UUID.randomUUID())
                .username("12205385")
                .displayName("Тест")
                .globalRole(GlobalRole.ADMIN)
                .teamRole(TeamRole.DEV)
                .enabled(true)
                .createdAt(Instant.now())
                .build();
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        User resolved = resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385",
                "realm_access", Map.of("roles", java.util.List.of("offline_access", "default-roles-hgsdlc")))));

        assertNull(resolved.getGlobalRole());
        assertEquals(java.util.Set.of(Role.DEV), resolved.getEffectiveRoles());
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
    void firstAppearanceOfAnAccountIsJournaledButLinkingAKnownOneIsNot() {
        when(userRepository.findByIdentityLink(ISSUER, "11962353")).thenReturn(Optional.empty());
        when(userRepository.findByUsername("11962353")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            user.setId(UUID.randomUUID());
            return user;
        });
        when(identityLinkRepository.findByUserIdAndIssuer(any(UUID.class), anyString()))
                .thenReturn(Optional.empty());
        when(identityLinkRepository.save(any(IdentityLinkEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        org.mockito.ArgumentCaptor<ru.hgd.sdlc.application.useractivity.model.UserActivityRecord> events =
                org.mockito.ArgumentCaptor.forClass(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.class);

        resolver.resolve(jwt(Map.of("iss", ISSUER, "sub", "11962353", "preferred_username", "11962353")));

        verify(recorder).record(events.capture());
        assertThat(events.getValue().getAction()).isEqualTo("admin.user.jit_created");
        assertThat(events.getValue().getUserId()).isEqualTo("11962353");
        assertThat(events.getValue().getEntityType()).isEqualTo("user");
        assertThat(events.getValue().getEntityId()).isNotBlank();

        // существующий пользователь с тем же именем — тот же человек, новую учётную запись не заводят
        when(userRepository.findByUsername("11962353")).thenReturn(Optional.of(dbUser(GlobalRole.ADMIN, true)));
        resolver.resolve(jwt(Map.of("iss", ISSUER, "sub", "reissued-subject", "preferred_username", "11962353")));
        verifyNoMoreInteractions(recorder);
    }

    @Test
    void rejectedProviderLoginIsJournaledWithItsReason() {
        User linked = dbUser(GlobalRole.ADMIN, false);
        when(userRepository.findByIdentityLink(ISSUER, "12205385")).thenReturn(Optional.of(linked));

        assertThrows(AccountDisabledException.class, () -> resolver.resolve(jwt(Map.of(
                "iss", ISSUER, "sub", "12205385"))));

        properties.getOidc().getJitProvision().setEnabled(false);
        when(userRepository.findByIdentityLink(ISSUER, "unknown")).thenReturn(Optional.empty());
        assertNull(resolver.resolve(jwt(Map.of("iss", ISSUER, "sub", "unknown"))));

        org.mockito.ArgumentCaptor<ru.hgd.sdlc.application.useractivity.model.UserActivityRecord> events =
                org.mockito.ArgumentCaptor.forClass(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.class);
        // отказ пишется независимо от транзакции входа — она откатывается исключением
        verify(recorder, times(2)).recordIndependent(events.capture());
        assertThat(events.getAllValues()).extracting(
                        ru.hgd.sdlc.application.useractivity.model.UserActivityRecord::getErrorCode)
                .containsExactly("user_disabled", "identity_not_linked");
        assertThat(events.getAllValues()).allSatisfy(event -> {
            assertThat(event.getType()).isEqualTo(ru.hgd.sdlc.domain.useractivity.UserActivityType.LOGIN_FAILED);
            assertThat(event.getResult()).isEqualTo(ru.hgd.sdlc.domain.useractivity.ActivityResult.DENIED);
        });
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
