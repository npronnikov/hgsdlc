package ru.hgd.sdlc.application.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import ru.hgd.sdlc.domain.auth.GlobalRole;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "auth")
@Validated
public class AuthProperties {
    private long sessionTtlSeconds = 86400;
    @Valid
    private Initialization initialization = new Initialization();
    private List<SeedUser> seedUsers = new ArrayList<>();
    /** OIDC/JWT-вход; включён фактом настройки jwk-set-uri (см. OidcAuthConfig).
     *  Без него — локальный вход логином/паролём (единственный режим по умолчанию). */
    private OidcProperties oidc = new OidcProperties();

    public long getSessionTtlSeconds() {
        return sessionTtlSeconds;
    }

    public void setSessionTtlSeconds(long sessionTtlSeconds) {
        this.sessionTtlSeconds = sessionTtlSeconds;
    }

    public Initialization getInitialization() {
        return initialization;
    }

    public void setInitialization(Initialization initialization) {
        this.initialization = initialization == null ? new Initialization() : initialization;
    }

    public List<SeedUser> getSeedUsers() {
        return seedUsers;
    }

    public void setSeedUsers(List<SeedUser> seedUsers) {
        this.seedUsers = seedUsers == null ? new ArrayList<>() : new ArrayList<>(seedUsers);
    }

    public OidcProperties getOidc() {
        return oidc;
    }

    public void setOidc(OidcProperties oidc) {
        this.oidc = oidc == null ? new OidcProperties() : oidc;
    }

    /**
     * JWT-аутентификация внешнего IdP. Имена конкретных провайдеров не зашиты:
     * всё, что отличает один IdP от другого, — это URI-и и маппинги здесь.
     */
    @Data
    public static class OidcProperties {
        private String jwkSetUri = "";
        private String issuerUri = "";
        private String audience = "";
        /** Public client_id SPA для Authorization Code + PKCE (публичен, как в discovery). */
        private String clientId = "hgsdlc-frontend";
        private String usernameClaim = "preferred_username";
        private String displayNameClaim = "name";
        /** Пути до списка ролей внутри claims (dot-path, напр. realm_access.roles). */
        private List<String> rolesClaims = List.of("realm_access.roles");
        /** Значение роли из токена -> GlobalRole; пусто = прямое совпадение имён. */
        private Map<String, GlobalRole> roleMap = new HashMap<>();
        /** Служебные роли IdP, не участвующие в маппинге (glob, '*' — любая последовательность). */
        private List<String> ignoredRolePatterns = List.of("offline_access", "uma_authorization", "default-roles-*");
        private int clockSkewSeconds = 30;
        /** Потолок exp-iat: защита от бессрочных токенов при ошибке конфигурации IdP. */
        private long maxTokenLifetimeSeconds = 3600;
        private JitProvision jitProvision = new JitProvision();

        @Data
        public static class JitProvision {
            /** Создавать пользователя при первом входе с неизвестным identity. */
            private boolean enabled = true;
        }
    }

    public static class Initialization {
        @NotNull
        private AuthInitializationMode mode = AuthInitializationMode.BOOTSTRAP;

        public AuthInitializationMode getMode() {
            return mode;
        }

        public void setMode(AuthInitializationMode mode) {
            this.mode = mode;
        }
    }

    public static class SeedUser {
        private String username;
        private String displayName;
        private String password;
        private String role;
        private List<String> roles = new ArrayList<>();
        private String globalRole;
        private String teamRole;

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getDisplayName() {
            return displayName;
        }

        public void setDisplayName(String displayName) {
            this.displayName = displayName;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public List<String> getRoles() {
            return roles;
        }

        public void setRoles(List<String> roles) {
            this.roles = roles == null ? new ArrayList<>() : new ArrayList<>(roles);
        }

        public String getGlobalRole() {
            return globalRole;
        }

        public void setGlobalRole(String globalRole) {
            this.globalRole = globalRole;
        }

        public String getTeamRole() {
            return teamRole;
        }

        public void setTeamRole(String teamRole) {
            this.teamRole = teamRole;
        }
    }
}
