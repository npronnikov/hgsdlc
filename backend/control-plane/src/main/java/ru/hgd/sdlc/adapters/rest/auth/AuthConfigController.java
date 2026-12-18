package ru.hgd.sdlc.adapters.rest.auth;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.auth.AuthProperties;

/**
 * Публичный конфиг способов входа (permitAll в SecurityConfig): фронтенд строит
 * по нему экран логина. Режим выводится из настроек, без флагов-переключателей:
 * OIDC включён ⟺ настроен jwk-set-uri; иначе — локальная форма логина/пароля.
 */
@RestController("authConfigController")
@RequestMapping("/api/auth")
public class AuthConfigController {
    private final AuthProperties authProperties;

    public AuthConfigController(AuthProperties authProperties) {
        this.authProperties = authProperties;
    }

    @GetMapping("/config")
    public OidcLoginConfig config() {
        AuthProperties.OidcProperties oidc = authProperties.getOidc();
        boolean oidcEnabled = !oidc.getJwkSetUri().isBlank();
        return new OidcLoginConfig(oidcEnabled,
                oidcEnabled ? blankToNull(oidc.getIssuerUri()) : null,
                oidcEnabled ? oidc.getClientId() : null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    public record OidcLoginConfig(boolean enabled, String issuer, String clientId) {
    }
}
