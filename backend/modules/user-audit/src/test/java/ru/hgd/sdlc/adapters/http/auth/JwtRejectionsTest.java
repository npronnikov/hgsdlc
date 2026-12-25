package ru.hgd.sdlc.adapters.http.auth;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Отказ декодера токена внешнего провайдера становится причиной журнала: типы декодера остаются в общей сборке. */
class JwtRejectionsTest {

    @Test
    void decoderFailureIsClassifiedByStableCode() {
        assertThat(JwtRejections.of(new JwtException("Jwt expired at 2026-12-22T00:00:00Z")).code()).isEqualTo("token_expired");
        assertThat(JwtRejections.of(new JwtException("The iss claim is not valid")).message())
                .isEqualTo("Provider token rejected: issuer");
    }

    @Test
    void validationFailureIsClassifiedByItsFirstRecognizedError() {
        JwtValidationException failure = new JwtValidationException("validation failed", List.of(
                new OAuth2Error("invalid_token", "The iss claim is not valid", null),
                new OAuth2Error("invalid_token", "Jwt expired at 2026-12-22T00:00:00Z", null)));

        assertThat(JwtRejections.of(failure).code()).isEqualTo("issuer_mismatch");
    }

    @Test
    void unclassifiableDecoderFailureIsStillARejection() {
        assertThat(JwtRejections.of(new JwtValidationException("An error occurred while attempting to decode the Jwt: ??",
                List.of(new OAuth2Error("invalid_token", "??", null)))).code()).isEqualTo("invalid_token");
        assertThat(JwtRejections.of(new JwtException("something unexpected")).code()).isEqualTo("invalid_token");
        // текст причины декодера собран из знаков самого токена и в журнал не идёт
        assertThat(JwtRejections.of(new JwtException("something unexpected")).message()).isEqualTo("Provider token rejected");
    }
}
