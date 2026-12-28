package ru.hgd.sdlc.adapters.http.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;
import ru.hgd.sdlc.application.auth.oidc.DefaultOidcLoginJournal;
import ru.hgd.sdlc.application.auth.oidc.OidcLoginJournal;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
import ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Отвергнутый токен внешнего провайдера — неудачный вход в журнале: с кодом причины и отпечатком токена,
 * без самого токена; ответ клиенту прежний. Классификация проверяется на настоящем декодере.
 */
class JwtAuthFilterJournalTest {

    private static final String ISSUER = "https://idp.example/realms/sigma";
    private static final String ME = "/api/auth/me";

    private static KeyPair signingKey;
    private static KeyPair otherKey;

    private final OidcUserResolver resolver = mock(OidcUserResolver.class);
    private final UserActivityRecorder recorder = mock(UserActivityRecorder.class);
    private final AuthJournal journal = new AuthJournal(recorder, new ServletRequestContextAdapter(new AuditUserActivityProperties()),
            new AuthEventCoalescer(60, recorder::record));

    @BeforeAll
    static void keys() throws Exception {
        signingKey = keyPair();
        otherKey = keyPair();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void expiredTokenIsJournaledWithItsCodeAndWithoutTheToken() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build());
        String expired = signed(signingKey, Instant.now().minus(Duration.ofSeconds(600)), Instant.now().minus(Duration.ofSeconds(300)), ISSUER, "user-1");

        assertThat(run(filter, "Bearer " + expired)).isEqualTo(401);

        UserActivityRecord event = recorded();
        assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
        assertThat(event.getAction()).isEqualTo("auth.login");
        assertThat(event.getUserId()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getDisplayName()).isEqualTo(UserActivityRecord.ANONYMOUS);
        assertThat(event.getAuthMethod()).isEqualTo("oidc");
        assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(event.getErrorCode()).isEqualTo("token_expired");
        assertThat(event.getErrorMessage()).isNull();
        assertThat(event.getContext().statusCode()).isEqualTo(401);
        assertThat(event.getContext().httpPath()).isEqualTo(ME);
        assertThat(event.getDetails()).containsEntry("reason", "token_expired")
                .containsEntry("token_fingerprint", CredentialFingerprint.token(expired))
                .containsEntry("has_issuer", true)
                .containsEntry("has_subject", true);
        // ни в одной колонке — ни обрывка токена: заголовка, полезной нагрузки, подписи
        String[] parts = expired.split("\\.");
        assertThat(event.toString()).doesNotContain(parts[0]).doesNotContain(parts[1]).doesNotContain(parts[2]);
    }

    @Test
    void secondAttemptInsideTheWindowIsCountedNotWritten() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build());
        String expired = signed(signingKey, Instant.now().minus(Duration.ofSeconds(600)), Instant.now().minus(Duration.ofSeconds(300)), ISSUER, "user-1");

        run(filter, "Bearer " + expired);
        run(filter, "Bearer " + expired);
        run(filter, "Bearer " + expired);

        // одна строка на токен и адрес за окно; повторы дописываются, когда окно закроется
        verify(recorder, times(1)).record(any());
        journal.flush();
        List<UserActivityRecord> events = recorded(2);
        assertThat(events.get(1).getCoalesceCount()).isEqualTo(2);
        assertThat(events.get(1).getDetails()).containsEntry("token_fingerprint", CredentialFingerprint.token(expired));
    }

    @Test
    void tokenSignedByAnotherKeyIsAnInvalidSignature() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(otherKey)).build());
        String foreign = signed(signingKey, Instant.now().minus(Duration.ofSeconds(60)), Instant.now().plus(Duration.ofSeconds(600)), ISSUER, "user-1");

        run(filter, "Bearer " + foreign);

        assertThat(recorded().getErrorCode()).isEqualTo("invalid_signature");
    }

    @Test
    void tokenOfAnotherIssuerIsAnIssuerMismatch() throws Exception {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build();
        decoder.setJwtValidator(new org.springframework.security.oauth2.core.OAuth2TokenValidator<>() {
            @Override
            public org.springframework.security.oauth2.core.OAuth2TokenValidatorResult validate(
                    org.springframework.security.oauth2.jwt.Jwt jwt) {
                return ISSUER.equals(jwt.getClaimAsString("iss"))
                        ? org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success()
                        : org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(
                                new org.springframework.security.oauth2.core.OAuth2Error("invalid_token",
                                        "The iss claim is not valid", null));
            }
        });
        JwtAuthFilter filter = filter(decoder);
        String foreign = signed(signingKey, Instant.now().minus(Duration.ofSeconds(60)), Instant.now().plus(Duration.ofSeconds(600)), "https://other.example", "user-1");

        run(filter, "Bearer " + foreign);

        assertThat(recorded().getErrorCode()).isEqualTo("issuer_mismatch");
    }

    @Test
    void garbageIsAMalformedToken() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build());

        run(filter, "Bearer aaa.bbb.ccc");
        run(filter, "Bearer eyJhbGciOiJSUzI1NiJ9..");

        assertThat(recorded(2)).extracting(UserActivityRecord::getErrorCode)
                .containsOnly("malformed_token");
    }

    @Test
    void unrecognizedDecoderFailureIsStillJournaled() throws Exception {
        JwtDecoder decoder = mock(JwtDecoder.class);
        when(decoder.decode(any())).thenThrow(new JwtException("something unexpected"));
        JwtAuthFilter filter = filter(decoder);
        String token = signed(signingKey, Instant.now().minus(Duration.ofSeconds(60)), Instant.now().plus(Duration.ofSeconds(600)), ISSUER, "user-1");

        run(filter, "Bearer " + token);

        UserActivityRecord event = recorded();
        assertThat(event.getErrorCode()).isEqualTo("invalid_token");
        assertThat(event.getErrorMessage()).isNull();
    }

    @Test
    void requestWithoutABearerTokenIsNotJournaled() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build());

        assertThat(pass(filter, null)).isEqualTo(599);
        // не JWT по форме: opaque-токен обрабатывает фильтр сессий
        assertThat(pass(filter, "Bearer 4e1e8654-3805-4397-b88d-dc250a894dbf")).isEqualTo(599);

        verifyNoInteractions(recorder);
    }

    @Test
    void rejectionOfTheDecoderIsNotJournaledTwiceByTheLoginJournal() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build());
        String expired = signed(signingKey, Instant.now().minus(Duration.ofSeconds(600)), Instant.now().minus(Duration.ofSeconds(300)), ISSUER, "user-1");

        run(filter, "Bearer " + expired);

        // распознаватель к отклонённому декодером токену не вызывался
        verifyNoInteractions(resolver);
    }

    @Test
    void journalFailureDoesNotChangeTheAnswer() throws Exception {
        JwtAuthFilter filter = filter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build());
        String expired = signed(signingKey, Instant.now().minus(Duration.ofSeconds(600)), Instant.now().minus(Duration.ofSeconds(300)), ISSUER, "user-1");
        doThrow(new IllegalStateException("journal is down")).when(recorder).record(any());

        run(filter, "Bearer " + expired);
    }

    // принятый токен: вход записан после обработки запроса — с настоящим кодом ответа, а не с ожидаемым 200;
    // повтор с тем же токен входом не становится
    @Test
    void acceptedTokenIsJournaledAsALoginAfterTheRequestWithItsRealStatus() throws Exception {
        User user = User.builder().id(UUID.randomUUID()).username("oidc-user").displayName("Oidc User")
                .globalRole(GlobalRole.ADMIN).enabled(true).createdAt(Instant.now()).build();
        when(resolver.resolve(any())).thenReturn(user);
        when(resolver.roleFromToken(any())).thenReturn(true);
        ProviderLoginJournal loginJournal = new ProviderLoginJournalAdapter(new DefaultOidcLoginJournal(recorder),
                new ServletRequestContextAdapter(new AuditUserActivityProperties()), resolver);
        String token = signed(signingKey, Instant.now().minus(Duration.ofSeconds(60)), Instant.now().plus(Duration.ofSeconds(600)), ISSUER, "user-1");
        JwtAuthFilter filter = new JwtAuthFilter(NimbusJwtDecoder.withPublicKey(publicKey(signingKey)).build(), resolver,
                new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules()), journal(loginJournal));

        assertThat(pass(filter, "Bearer " + token, 202)).isEqualTo(202);
        assertThat(pass(filter, "Bearer " + token, 204)).isEqualTo(204);

        ArgumentCaptor<UserActivityRecord> login = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(1)).record(login.capture());
        assertThat(login.getValue().getType()).isEqualTo(UserActivityType.LOGIN);
        assertThat(login.getValue().getContext().statusCode()).isEqualTo(202);
        assertThat(login.getValue().getEntityId()).isEqualTo(CredentialFingerprint.token(token));
        assertThat(login.getValue().getAuthMethod()).isEqualTo("oidc");
        assertThat(login.getValue().getDetails()).containsEntry("issuer", ISSUER).containsEntry("role_source", "token");
        assertThat(login.getValue().toString()).doesNotContain(token);
    }

    private JwtAuthFilter filter(JwtDecoder decoder) {
        return new JwtAuthFilter(decoder, resolver, new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules()),
                journal);
    }

    private JwtAuthFilter filter(JwtDecoder decoder, ProviderLoginJournal loginJournal) {
        return new JwtAuthFilter(decoder, resolver, new JsonAuthErrorHandler(new ObjectMapper().findAndRegisterModules()),
                journal(loginJournal));
    }

    /** Тот же журнал, которому виден и вход по токену провайдера. */
    private AuthJournal journal(ProviderLoginJournal loginJournal) {
        return new AuthJournal(recorder, new ServletRequestContextAdapter(new AuditUserActivityProperties()),
                new AuthEventCoalescer(60, recorder::record), null, loginJournal);
    }

    /** 401 — прежний ответ отклонённому токену, в общем конверте ошибок API. */
    private int run(JwtAuthFilter filter, String authorization) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(authorization), response, UNREACHED);
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("\"status\":\"error\"").contains("\"code\":\"unauthorized\"");
        return response.getStatus();
    }

    /** Пропускает запрос через фильтр; цепочка за ним отвечает 599 — до неё доходят только принятые запросы. */
    private int pass(JwtAuthFilter filter, String authorization) throws Exception {
        return pass(filter, authorization, 599);
    }

    /** Цепочка за фильтром отвечает заданным кодом — его и уносит событие входа. */
    private int pass(JwtAuthFilter filter, String authorization, int chainAnswer) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(authorization), response, (req, res) -> ((HttpServletResponse) res).setStatus(chainAnswer));
        return response.getStatus();
    }

    private static MockHttpServletRequest request(String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", ME);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }

    private static final FilterChain UNREACHED = (req, res) -> ((HttpServletResponse) res).setStatus(599);

    private UserActivityRecord recorded() {
        return recorded(1).getFirst();
    }

    private List<UserActivityRecord> recorded(int count) {
        ArgumentCaptor<UserActivityRecord> captor = ArgumentCaptor.forClass(UserActivityRecord.class);
        verify(recorder, times(count)).record(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(event -> {
            assertThat(event.getType()).isEqualTo(UserActivityType.LOGIN_FAILED);
            assertThat(event.getAction()).isEqualTo("auth.login");
        });
        return captor.getAllValues();
    }

    private static RSAPublicKey publicKey(KeyPair pair) {
        return (RSAPublicKey) pair.getPublic();
    }

    private static KeyPair keyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** Токен, подписанный настоящим закрытым ключом: декодер проверяет подпись и сроки по-настоящему. */
    private static String signed(KeyPair pair, Instant issuedAt, Instant expiresAt, String issuer, String subject) {
        JWK jwk = new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey((RSAPrivateKey) pair.getPrivate()).build();
        NimbusJwtEncoder encoder = new NimbusJwtEncoder((jwkSelector, context) -> jwkSelector.select(new JWKSet(jwk)));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).subject(subject).issuedAt(issuedAt).expiresAt(expiresAt)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims))
                .getTokenValue();
    }
}
