package ru.hgd.sdlc.application.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "auth")
@Validated
public class AuthProperties {
    private long sessionTtlSeconds = 86400;
    @Valid
    private Initialization initialization = new Initialization();
    private List<SeedUser> seedUsers = new ArrayList<>();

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
