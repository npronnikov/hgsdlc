package ru.hgd.sdlc.adapters.http.auth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.hgd.sdlc.domain.auth.ApiKeyEntity;
import ru.hgd.sdlc.domain.auth.ApiKeyPrincipal;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Актёр отклонённого запроса — только тот, кого установили фильтры аутентификации этого же запроса. */
class CredentialIdentifierTest {

    private static final UUID SESSION = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String TOKEN = "4e1e8654-3805-4397-b88d-dc250a894dbf";
    private static final String KEY = "hgd_0123456789abcdef";

    private final CredentialIdentifier identifier = new CredentialIdentifier();

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sessionEstablishedByTheFiltersNamesItsUser() {
        MockHttpServletRequest request = request("Bearer " + TOKEN);
        AuthenticationTrace.mark(request, AuthenticationTrace.SESSION, SESSION);
        login("alice", "Alice");

        Optional<CredentialIdentifier.Identified> identified = identifier.identify(request);

        assertThat(identified).isPresent();
        assertThat(identified.get().userId()).isEqualTo("alice");
        assertThat(identified.get().displayName()).isEqualTo("Alice");
        assertThat(identified.get().sessionId()).isEqualTo(SESSION.toString());
        assertThat(identified.get().authMethod()).isEqualTo("session");
        assertThat(identified.get().onBehalfOf()).isNull();
    }

    @Test
    void apiKeyEstablishedByTheFiltersNamesItsCreator() {
        ApiKeyEntity key = new ApiKeyEntity(SESSION, "ci", "hgd_ab12", "hash",
                Instant.now().plusSeconds(3600), Instant.now(), "admin", Set.of(java.util.UUID.randomUUID().toString()),
                ru.hgd.sdlc.domain.auth.ApiKeyActor.system());
        MockHttpServletRequest request = request("ApiKey " + KEY);
        AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY, SESSION);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new ApiKeyPrincipal(key), null, List.of()));

        Optional<CredentialIdentifier.Identified> identified = identifier.identify(request);

        assertThat(identified).isPresent();
        assertThat(identified.get().userId()).isEqualTo("admin");
        assertThat(identified.get().displayName()).isNull();
        assertThat(identified.get().sessionId()).isEqualTo(SESSION.toString());
        assertThat(identified.get().authMethod()).isEqualTo("api_key");
        assertThat(identified.get().onBehalfOf()).isEqualTo("api_key:ci");
    }

    // предъявленные, но не проверенные учётные данные владельца не называют: базу журнал не читает
    @Test
    void presentedCredentialsAloneNameNobody() {
        assertThat(identifier.identify(request("Bearer " + TOKEN))).isEmpty();
        assertThat(identifier.identify(request("ApiKey " + KEY))).isEmpty();
        // клеймы читаются, но подпись не проверена — именем актёра они не становятся
        assertThat(identifier.identify(request("Bearer " + unverifiedJwt("admin")))).isEmpty();
        assertThat(identifier.identify(request("Basic dXNlcjpwYXNz"))).isEmpty();
        assertThat(identifier.identify(request(null))).isEmpty();
    }

    // вход в контексте нити без следа на запросе — не актёр
    @Test
    void loginInTheThreadWithoutATraceIsNotTheActor() {
        login("alice", "Alice");

        assertThat(identifier.identify(request("Bearer " + TOKEN))).isEmpty();
    }

    @Test
    void traceWithoutAPrincipalNamesNobody() {
        // фильтр ключей оставляет след способа входа и у отвергнутого ключа
        MockHttpServletRequest request = request("ApiKey " + KEY);
        AuthenticationTrace.mark(request, AuthenticationTrace.API_KEY, null);

        assertThat(identifier.identify(request)).isEmpty();
    }

    private static MockHttpServletRequest request(String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/admin/users;x=1");
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }

    private static void login(String username, String displayName) {
        User user = User.builder().id(UUID.randomUUID()).username(username).displayName(displayName)
                .enabled(true).globalRole(GlobalRole.ADMIN).createdAt(Instant.now()).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of()));
    }

    /** Токен в форме JWT с субъектом в клеймах и негодной подписью. */
    private static String unverifiedJwt(String subject) {
        Base64.Encoder base64 = Base64.getUrlEncoder().withoutPadding();
        return base64.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + base64.encodeToString(("{\"sub\":\"" + subject + "\",\"iss\":\"https://idp.example\"}")
                        .getBytes(StandardCharsets.UTF_8)) + ".unverified";
    }
}
