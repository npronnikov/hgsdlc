package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import ru.hgd.sdlc.adapters.http.auth.AuthEventJournal;
import ru.hgd.sdlc.adapters.http.auth.ProviderLoginJournal;
import ru.hgd.sdlc.adapters.http.auth.JsonAuthErrorHandler;
import ru.hgd.sdlc.adapters.http.auth.JwtAuthFilter;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * OIDC-бины. Создаются только при настроенном {@code auth.oidc.jwk-set-uri}:
 * работа без внешнего IdP — первоклассный режим (local/e2e/изолированные стенды),
 * и декодер с пустым URI просто не собирается. Отдельно от SecurityConfig, чтобы
 * контексты без OIDC (см. StaticFrontendSecurityTest) не требовали этих зависимостей.
 */
@Configuration("oidcAuthConfig")
public class OidcAuthConfig {

    /**
     * jwk-set-uri, а не issuer-uri: issuer-uri запускает OIDC-discovery на старте
     * (fetch метаданных) и приложение не поднимается без живого IdP. Nimbus тянет
     * JWKS лениво — при первом decode. Подписи — whitelist в коде: только RS256.
     */
    @Bean
    @Conditional(JwkSetUriConfigured.class)
    public JwtDecoder jwtDecoder(AuthProperties authProperties) {
        AuthProperties.OidcProperties oidc = authProperties.getOidc();
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withJwkSetUri(oidc.getJwkSetUri())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(tokenValidator(oidc));
        return decoder;
    }

    @Bean
    @Conditional(JwkSetUriConfigured.class)
    public JwtAuthFilter jwtAuthFilter(
            JwtDecoder jwtDecoder,
            OidcUserResolver userResolver,
            JsonAuthErrorHandler errorHandler,
            ObjectProvider<ProviderLoginJournal> loginJournal,
            ObjectProvider<AuthEventJournal> authJournal
    ) {
        return new JwtAuthFilter(jwtDecoder, userResolver, errorHandler, loginJournal.getIfAvailable(),
                authJournal.getIfAvailable());
    }

    private static OAuth2TokenValidator<Jwt> tokenValidator(AuthProperties.OidcProperties oidc) {
        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        validators.add(new JwtTimestampValidator(Duration.ofSeconds(oidc.getClockSkewSeconds())));
        if (!oidc.getIssuerUri().isBlank()) {
            validators.add(new JwtClaimValidator<>("iss", oidc.getIssuerUri()::equals));
        }
        if (!oidc.getAudience().isBlank()) {
            validators.add(audienceValidator(oidc.getAudience()));
        }
        validators.add(lifetimeValidator(oidc.getMaxTokenLifetimeSeconds()));
        return new DelegatingOAuth2TokenValidator<>(validators);
    }

    /** aud может быть строкой или массивом (JWT-спек допускает оба) — свой валидатор
     *  вместо JwtClaimValidator<List<String>>, падающего на строковом aud. */
    private static OAuth2TokenValidator<Jwt> audienceValidator(String audience) {
        return jwt -> {
            Object claimValue = jwt.getClaim("aud");
            boolean matches = audience.equals(claimValue)
                    || (claimValue instanceof Collection<?> values && values.contains(audience));
            return matches
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                            "The aud claim is missing or does not contain '" + audience + "'", null));
        };
    }

    /** exp-iat ≤ max-token-lifetime-seconds: страховка от бессрочных токенов. */
    private static OAuth2TokenValidator<Jwt> lifetimeValidator(long maxLifetimeSeconds) {
        return jwt -> {
            Instant issuedAt = jwt.getIssuedAt();
            Instant expiresAt = jwt.getExpiresAt();
            if (issuedAt == null || expiresAt == null) {
                return OAuth2TokenValidatorResult.success();
            }
            boolean valid = !expiresAt.isBefore(issuedAt)
                    && expiresAt.getEpochSecond() - issuedAt.getEpochSecond() <= maxLifetimeSeconds;
            return valid
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                            "Token lifetime exceeds the configured maximum", null));
        };
    }

    /** OIDC включён ⟺ jwk-set-uri непуст (env-переменная задана и не blank). */
    static class JwkSetUriConfigured implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String jwkSetUri = context.getEnvironment().getProperty("auth.oidc.jwk-set-uri");
            return jwkSetUri != null && !jwkSetUri.isBlank();
        }
    }
}
